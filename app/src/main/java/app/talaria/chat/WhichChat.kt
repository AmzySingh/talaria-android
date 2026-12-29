package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import kotlinx.coroutines.flow.StateFlow

/**
 * Which chat a screen is on: its agent, its id once it has one, the names what is kept for it goes by, and the agent's own record of it.
 * [ChatModel] changes it (another agent picked for a new chat, a first message sent); everything else about the chat reads it here.
 */
class WhichChat(
    private val agents: StateFlow<List<AgentConfig>>,
    agentId: String,
    session: SessionDto?,
    /** A new chat opened with text in the box ("Ask {agent} instead"): drafted apart from an ordinary new chat. */
    private val prefilled: Boolean,
) {
    var agentId by mutableStateOf(agentId)
    /** Null: a new chat, with nothing sent yet. */
    var session by mutableStateOf(session)
    val sessionId: String? get() = session?.id
    val agent: AgentConfig? get() = agents.value.firstOrNull { it.id == agentId }

    /** What the phone keeps for this chat goes by this. Null: a new one. */
    val key: String? get() = sessionId?.let { chatKey(agentId, it) }
    /** Where its unsent typing is kept. */
    val box: String get() = key ?: Drafts.newChat(agentId, prefilled)

    /** The chat's own totals from the agent: the only model/token facts Hermes keeps about older replies. */
    var info by mutableStateOf(session)
        private set
    /** [info] is the agent's own record, not what the chat was opened with: naming no model, it says that there is none. */
    var recordIn = false
        private set
    fun recorded(record: SessionDto) { info = record; recordIn = true }
}
