package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.api.Skill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * `GET /v1/skills` per agent for the / menu, read as a chat opens, and again only once the list is [FRESH_MS] old (the old one stays meanwhile). An agent that couldn't list them (Hermes answers
 * 500 on current versions) isn't asked again for a while: every chat that opens would otherwise ask once more.
 */
class SkillCatalog(private val clients: (String) -> HermesClient?, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val _skills = MutableStateFlow<Map<String, List<Skill>>>(emptyMap())
    val skills: StateFlow<Map<String, List<Skill>>> = _skills.asStateFlow()

    /** One question to one client. A changed address or key makes a new client, and that one starts afresh. */
    private class Attempt(val client: HermesClient, val at: Long) { var done = false; val over = Job() }
    private val attempts = HashMap<String, Attempt>()

    suspend fun load(agentId: String) {
        val client = clients(agentId) ?: return
        val mine = Attempt(client, now())
        val asking = synchronized(attempts) {
            val last = attempts[agentId]
            if (last != null && last.client === client) {
                if (last.over.isActive) return@synchronized last
                if (now() - last.at < (if (last.done) FRESH_MS else AGAIN_MS)) return
            } else if (last != null) _skills.update { it - agentId } // another machine's skills
            attempts[agentId] = mine; null
        }
        // Another chat asks already. It can be left before the answer comes, and then this one asks.
        if (asking != null) { asking.over.join(); return load(agentId) }
        try {
            val list = client.skills()
            synchronized(attempts) { if (attempts[agentId] === mine && clients(agentId) === client) { mine.done = true; _skills.update { it + (agentId to list) } } }
        } catch (e: CancellationException) {
            synchronized(attempts) { if (attempts[agentId] === mine) attempts.remove(agentId) } // the chat was left before an answer came
            throw e
        } catch (_: Exception) {
        } finally { mine.over.complete() }
    }

    companion object {
        const val AGAIN_MS = 15 * 60_000L
        const val FRESH_MS = 10 * 60_000L
    }
}
