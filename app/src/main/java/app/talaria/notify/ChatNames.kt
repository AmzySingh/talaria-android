package app.talaria.notify

import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.data.ChatCache
import app.talaria.ui.common.firstWords
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** What a notice calls a chat and its agent, and whether they are still there to be spoken of. */
class ChatNames(
    private val agents: StateFlow<List<AgentConfig>>,
    private val cache: ChatCache,
    private val clients: (String) -> HermesClient?,
) {
    fun agent(agentId: String): String = agents.value.firstOrNull { it.id == agentId }?.name ?: "The agent"

    /** From memory: no disk, so it can be asked for every word a task streams. */
    fun chat(agentId: String, sessionId: String?, fallback: String): String =
        known(agentId, sessionId) ?: firstWords(fallback).ifBlank { "Your chat" }

    private fun known(agentId: String, sessionId: String?): String? = sessionId?.let { nameIn(cache.knownSessions(agentId), it) }
    private fun nameIn(chats: List<SessionDto>?, id: String): String? =
        chats?.firstOrNull { it.id == id }?.let { it.title?.takeIf { t -> t.isNotBlank() } ?: it.preview?.let { p -> firstWords(p) }?.ifBlank { null } }

    /**
     * #222: the name a chat has now; without a title, and not in the saved list either, its first words, which Hermes gives only in
     * its listing. Null: it didn't say.
     */
    suspend fun now(agentId: String, sessionId: String): String? = withTimeoutOrNull(10_000) {
        val client = clients(agentId) ?: return@withTimeoutOrNull null
        try {
            client.getSession(sessionId).title?.ifBlank { null } ?: known(agentId, sessionId) ?: nameIn(client.listSessions(0).data, sessionId)
        } catch (_: ApiException) { null }
    }

    /** A notice's title starts with the state: the phone cuts off the end, so that is the chat's name. */
    fun titled(state: String, agentId: String, sessionId: String?, fallback: String) = "$state · ${chat(agentId, sessionId, fallback)}"
    /** Its second line starts with the agent: ":" before the agent's own words, " · " before the app's. */
    fun agentSays(agentId: String, words: String?) = agent(agentId) + if (words.isNullOrBlank()) "" else ": $words"
    fun about(agentId: String, words: String) = "${agent(agentId)} · $words"

    /** The agent was removed, or the chat deleted: its notices were taken back, and none comes again. */
    fun gone(agentId: String, sessionId: String) = agents.value.none { it.id == agentId } || cache.gone(agentId, sessionId)
}
