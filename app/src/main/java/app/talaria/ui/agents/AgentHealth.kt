package app.talaria.ui.agents

import app.talaria.api.ApiException
import app.talaria.api.Capabilities
import app.talaria.api.HermesClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class Reach { Checking, Online, KeyRejected, KeyUnreadable, Unreachable }

/**
 * What the last check, or a good answer since, found. [rechecking] (#203): a newer check is due or under way, so [reach] is only
 * what was known before it. [tailscaleOff]: the agent gave no answer, and the phone said right then that Tailscale was off.
 */
data class AgentStatus(val reach: Reach, val version: String? = null, val caps: Capabilities? = null, val rechecking: Boolean = false, val tailscaleOff: Boolean = false)

/**
 * 1.10.0: what `/health/detailed` warns of, in the owner's words, and how many tasks the agent's API is working on now
 * (null: this Hermes doesn't say). Its own names and numbers are never shown.
 */
data class Readiness(val warnings: List<String> = emptyList(), val running: Int? = null) {
    companion object {
        /** Used space at which storage counts as almost full, whatever the agent's own check says. */
        const val DISK_FULL_PERCENT = 90.0

        fun of(d: app.talaria.api.HealthDetailed): Readiness {
            val r = d.readiness
            val checks = r?.get("checks") as? kotlinx.serialization.json.JsonObject
            fun check(name: String) = checks?.get(name) as? kotlinx.serialization.json.JsonObject
            fun bad(c: kotlinx.serialization.json.JsonObject?) = c?.str("status")?.let { it != "ok" } == true
            val disk = check("disk")
            val used = (disk?.get("used_percent") as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull
            val known = setOf("disk", "state_db", "background_queues")
            val w = listOfNotNull(
                "Agent restarting".takeIf { d.gateway_state == "draining" },
                "Storage almost full".takeIf { bad(disk) || (used != null && used >= DISK_FULL_PERCENT) },
                "Chat history temporarily unavailable".takeIf { bad(check("state_db")) },
                // Anything else the agent says isn't right, once, without its own words.
                "The agent reports a problem".takeIf { checks?.entries.orEmpty().any { (k, v) -> k !in known && bad(v as? kotlinx.serialization.json.JsonObject) } || bad(check("background_queues")) },
            )
            return Readiness(w, d.activeApiRuns)
        }
        private fun kotlinx.serialization.json.JsonObject.str(k: String) = (get(k) as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        private val kotlinx.serialization.json.JsonPrimitive.doubleOrNull: Double? get() = content.toDoubleOrNull()
    }
}

/**
 * §7.1: `/health`, then `/v1/capabilities`, on app start, pull-to-refresh, and (#203) when the app comes back to the front or its
 * network changes; after those two, an agent that can't be reached is looked at three times more ([LOOKS_MS]). Never in the
 * background. At most one check per agent at a time. Everything here is kept on [scope]'s one thread.
 */
class AgentHealth(
    private val clients: (String) -> HermesClient?, private val scope: CoroutineScope,
    private val tailscaleOff: () -> Boolean = { false }, private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val _status = MutableStateFlow<Map<String, AgentStatus>>(emptyMap())
    val status: StateFlow<Map<String, AgentStatus>> = _status.asStateFlow()

    /** Every check, good answer and change of network gets the next number, so what is older never overwrites what is newer. */
    private val count = java.util.concurrent.atomic.AtomicLong()
    /** By agent: the number of what [status] says, or of the change since which nothing older counts. */
    private val known = HashMap<String, Long>()
    /** By agent: whom [status] is about. An edited address or key gets another client: nothing known of the old one is true of it. */
    private val about = HashMap<String, HermesClient?>()
    private class Check(val client: HermesClient?, val job: Job)
    private val running = HashMap<String, Check>()
    /** Whose checks are under way, for who waits for them. */
    private val busy = MutableStateFlow<Set<String>>(emptySet())
    private var due: Job? = null
    private var looks: Job? = null

    private val _cameBack = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** How often each agent was found reachable after it wasn't, or after a change that may have cut it off. What couldn't be read of it before is worth reading again, once each time. */
    val cameBack: StateFlow<Map<String, Int>> = _cameBack.asStateFlow()
    /** Changed networks or came to the front, and hasn't answered since. */
    private val changed = HashSet<String>()

    /**
     * 1.10.0: reads `/health/detailed` once, when a screen that shows it opens, never on a timer. Not kept here: each screen
     * holds what it read while it is open, so nothing old is shown first or left behind. Unreadable: nothing is said.
     */
    suspend fun readDetailed(agentId: String): Readiness? =
        try { clients(agentId)?.healthDetailed()?.let { Readiness.of(it) } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    /** Checks each, and waits for them. One being checked already, or about to be, isn't asked a second time. */
    suspend fun refresh(agentIds: List<String>) = scope.launch {
        while (true) (due?.takeIf { it.isActive } ?: break).join()
        // Each as it answers: one that is off, and takes its time, doesn't keep the others "Checking…".
        agentIds.forEach { check(it) }
        for (id in agentIds) while (true) (running[id] ?: break).job.join()
    }.join()

    /**
     * #203: the network changed, or the app is back in front: what was known may be over. All are checked once more, one second
     * after the last such change (a VPN going on is several), and only if still [wanted]. Nothing found before it counts any more.
     */
    fun checkAgain(agentIds: () -> List<String>, wanted: () -> Boolean) {
        for (id in agentIds()) { changed += id; known[id] = count.incrementAndGet(); _status.update { all -> all[id]?.let { all + (id to it.copy(rechecking = true)) } ?: all } }
        due?.cancel(); looks?.cancel()
        due = scope.launch {
            delay(TOGETHER_MS)
            if (!wanted()) return@launch
            agentIds().forEach { check(it, anew = true) }
            looks = scope.launch { lookAgain(agentIds().associateWith { clients(it) }, wanted) } // not part of [due]: who asks for a check doesn't wait for these
        }
    }

    /**
     * A VPN just turned on needs some seconds. Whoever can't be reached is looked at again, [LOOKS_MS] after the check: quietly, the
     * words stay until there is news. It ends for an agent that has answered (or refuses the key, or got another address), and for
     * all with the next change or once the app isn't [wanted] in front. A check still under way counts as that look.
     */
    private suspend fun lookAgain(whom: Map<String, HermesClient?>, wanted: () -> Boolean) {
        var left = whom; var at = 0L
        for (t in LOOKS_MS) {
            delay(t - at); at = t
            if (!wanted()) return
            left = left.filter { (id, c) -> c != null && clients(id) === c && (id in running || _status.value[id]?.reach == Reach.Unreachable) }
            if (left.isEmpty()) return
            left.keys.forEach { check(it, quiet = true) }
        }
    }

    /**
     * [anew]: one under way began before the change, so it ends unheard. So does one with an address or key that is no longer the
     * agent's. [quiet]: nobody asked, so an agent said to be unreachable is still said to be, until this has found something.
     */
    private fun check(id: String, anew: Boolean = false, quiet: Boolean = false) {
        val client = clients(id)
        running[id]?.let {
            if (!anew && it.client === client) {
                // The owner asks while a quiet one is under way: it is shown as theirs.
                if (!quiet) _status.update { all -> all[id]?.takeIf { s -> s.reach == Reach.Unreachable }?.let { s -> all + (id to s.copy(rechecking = true)) } ?: all }
                return
            }
            it.job.cancel()
        }
        val number = count.incrementAndGet()
        val same = id in about && about[id] === client
        if (!same) { about[id] = client; _seenOff.update { it - id } }
        _status.update { all -> all + (id to (all[id]?.takeIf { same }?.let { if (quiet && it.reach == Reach.Unreachable) it else it.copy(rechecking = true) } ?: AgentStatus(Reach.Checking))) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val found = if (client == null) AgentStatus(Reach.Unreachable) else probe(client, tailscaleOff)
            running.remove(id)
            // Another address or key meanwhile: this says nothing of it, so it gets a check of its own.
            val current = clients(id)
            if (current === client) record(id, number, found) else if (current != null) check(id)
            if (id !in running) busy.update { it - id }
        }
        running[id] = Check(client, job); busy.update { it + id }
        job.start()
    }

    private fun record(id: String, number: Long, found: AgentStatus) {
        if (number < (known[id] ?: 0)) {
            // Something newer is known: at most what this one read of the agent is added to it.
            if (found.reach == Reach.Online) _status.update { all -> all[id]?.takeIf { it.reach == Reach.Online }?.let { all + (id to it.copy(version = found.version, caps = found.caps)) } ?: all }
            return
        }
        known[id] = number
        put(id, found)
    }

    private fun put(id: String, now: AgentStatus) {
        val was = _status.value[id]?.reach
        _status.update { it + (id to now) }
        if (now.reach == Reach.Online && (changed.remove(id) || was != Reach.Online)) _cameBack.update { it + (id to (it[id] ?: 0) + 1) }
    }

    /** #203: the agent answered something asked with its key: it is there, whatever a check said before. From any thread; costs no request. */
    fun answered(id: String, client: HermesClient) {
        val number = count.incrementAndGet()
        scope.launch {
            // Within the second after a change the answer may still be from before it: the check that is due says.
            if (due?.isActive == true || clients(id) !== client || number < (known[id] ?: 0)) return@launch
            known[id] = number
            val was = _status.value[id]?.takeIf { about[id] === client }
            if (was == null) { about[id] = client; _seenOff.update { it - id } }
            put(id, AgentStatus(Reach.Online, was?.version, was?.caps))
        }
    }

    // ---- "X is available again." ----
    /** Agents the owner has seen as unreachable, and hasn't been told are back. */
    private val _seenOff = MutableStateFlow<Set<String>>(emptySet())
    private val saidBack = HashMap<String, Long>()

    /** These are on screen as unreachable, with the app in front and unlocked. */
    fun seenOff(ids: Collection<String>) { if (ids.isNotEmpty()) _seenOff.update { it + ids } }

    /**
     * Waits until agents seen as unreachable are back, and gives them once: those that come back with the same check together.
     * Only with the app [front] and not [locked]; until then they wait. One said a moment ago isn't given again ([QUIET_MS]):
     * a connection that comes and goes would say it over and over.
     */
    suspend fun nextBack(front: StateFlow<Boolean>, locked: StateFlow<Boolean>): Set<String> {
        fun back(all: Map<String, AgentStatus>, seen: Set<String>) = seen.filterTo(LinkedHashSet()) { id -> all[id].let { it?.reach == Reach.Online && !it.rechecking } }
        while (true) {
            combine(_status, _seenOff, front, locked) { all, seen, f, l -> f && !l && back(all, seen).isNotEmpty() }.first { it }
            withTimeoutOrNull(2 * TOGETHER_MS) { combine(_status, _seenOff, busy) { all, seen, b -> seen.none { it in b || all[it]?.rechecking == true } }.first { it } }
            if (!front.value || locked.value) continue
            val ids = back(_status.value, _seenOff.value)
            _seenOff.update { it - ids }
            val say = ids.filterTo(LinkedHashSet()) { id -> saidBack[id].let { it == null || now() - it >= QUIET_MS } }
            say.forEach { saidBack[it] = now() }
            if (say.isNotEmpty()) return say
        }
    }

    companion object {
        /** Changes, and agents coming back, this close together are one. */
        const val TOGETHER_MS = 1_000L
        const val QUIET_MS = 30_000L
        /** After the check that follows a change or a return: when an agent that can't be reached is looked at again. */
        val LOOKS_MS = listOf(3_000L, 8_000L, 20_000L)

        /** [tailscaleOff] is read after a failure, never before the request. */
        suspend fun probe(client: HermesClient, tailscaleOff: () -> Boolean = { false }): AgentStatus {
            fun unreachable(e: Exception, version: String? = null) = AgentStatus(Reach.Unreachable, version, tailscaleOff = (e as? ApiException)?.kind == ApiException.Kind.Network && tailscaleOff())
            val health = try { client.health() } catch (e: CancellationException) { throw e } catch (e: Exception) { return unreachable(e) }
            return try {
                AgentStatus(Reach.Online, health.version, client.capabilities())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.kind == ApiException.Kind.Unauthorized) AgentStatus(Reach.KeyRejected, health.version)
                else if (e.keyUnreadable) AgentStatus(Reach.KeyUnreadable, health.version)
                else unreachable(e, health.version)
            } catch (e: Exception) {
                unreachable(e, health.version)
            }
        }
    }
}

/** §7.1 dot colours: Online = agent colour, Key rejected = amber, Unreachable = grey. */
fun dotColor(agent: app.talaria.data.AgentConfig, status: AgentStatus?): androidx.compose.ui.graphics.Color = when (status?.reach) {
    Reach.KeyRejected, Reach.KeyUnreadable -> app.talaria.ui.theme.T.amber
    Reach.Unreachable -> app.talaria.ui.theme.T.grey
    else -> app.talaria.ui.theme.T.agent(agent.color)
}

fun statusWord(status: AgentStatus?): String = when (status?.reach) {
    Reach.Online -> "Online"
    Reach.KeyRejected -> "Key rejected"
    Reach.KeyUnreadable -> "Couldn't read the key on this phone"
    Reach.Unreachable -> "Unreachable"
    else -> "Checking…"
}
