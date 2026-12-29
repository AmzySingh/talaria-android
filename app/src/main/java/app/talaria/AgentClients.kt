package app.talaria

import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/** The client and the key of each agent: one client for each, made anew when its address changes. */
class AgentClients(
    private val store: AppStore,
    private val agents: StateFlow<List<AgentConfig>>,
    private val http: OkHttpClient,
    private val allowCleartextLocalhost: Boolean,
    private val onAnswer: (agentId: String, client: HermesClient) -> Unit,
) {
    private val keys = ConcurrentHashMap<String, String>()
    private val clients = ConcurrentHashMap<String, Pair<String, HermesClient>>()

    /** The key is read lazily per request. One at a time: two threads must not each make one. */
    @Synchronized fun of(agentId: String): HermesClient? {
        val agent = agents.value.firstOrNull { it.id == agentId } ?: return null
        clients[agentId]?.let { (url, c) -> if (url == agent.baseUrl) return c }
        val base = HermesClient.parseBaseUrl(agent.baseUrl, allowCleartextLocalhost) ?: return null
        val boundUrl = agent.baseUrl
        // A key goes only to the address it was saved with: an old client left over after an edit sends none.
        val c = HermesClient(base, {
            val cacheKey = "$agentId|$boundUrl"
            keys[cacheKey] ?: runBlocking {
                store.apiKeyFor(agentId, boundUrl).also { k ->
                    // Saved for this very address, but the phone can't read it: a request without it would only come back as "rejected the key".
                    if (k == null && store.hasKey(agentId) && store.agentsNow().any { it.id == agentId && it.baseUrl == boundUrl })
                        throw ApiException(ApiException.Kind.Network, code = ApiException.KEY_UNREADABLE)
                }
            }?.also { keys[cacheKey] = it }
        }, http, onAnswer = { onAnswer(agentId, it) })
        clients[agentId] = agent.baseUrl to c
        return c
    }

    fun forgetKey(agentId: String) {
        keys.keys.removeAll { it.startsWith("$agentId|") }
        clients.remove(agentId)
    }

    /** Reads every agent's key as it is saved, so that no request has to wait for storage. Never returns. */
    suspend fun warmKeys() {
        agents.collect { list ->
            list.forEach { a ->
                val k = "${a.id}|${a.baseUrl}"
                if (!keys.containsKey(k)) store.apiKeyFor(a.id, a.baseUrl)?.let { keys[k] = it }
            }
        }
    }
}
