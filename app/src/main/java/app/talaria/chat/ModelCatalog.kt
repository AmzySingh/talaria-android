package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.api.ModelOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** `/api/model/options` per agent, kept for the app run, read again as a chat opens once it is [FRESH_MS] old, and on each picker open (refresh=1 only on an explicit tap). */
class ModelCatalog(private val now: () -> Long = { System.nanoTime() / 1_000_000 }, private val clients: (String) -> HermesClient?) {
    private val _options = MutableStateFlow<Map<String, ModelOptions>>(emptyMap())
    val options: StateFlow<Map<String, ModelOptions>> = _options.asStateFlow()
    /** One lock per agent: a slow agent must not hold up another agent's picker. */
    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lock(agentId: String) = locks.getOrPut(agentId) { Mutex() }
    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    /** Agents whose list couldn't be fetched (offline, key rejected): the picker says so instead of spinning. */
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    /** When each list was last read: the agent's own model can have been changed on its machine since. */
    private val readAt = ConcurrentHashMap<String, Long>()
    /** The address each list is from: at another one the agent starts afresh. */
    private val readFrom = ConcurrentHashMap<String, okhttp3.HttpUrl>()
    private fun clientOf(agentId: String): HermesClient? = clients(agentId)?.also { c ->
        if (readFrom[agentId].let { it != null && it != c.baseUrl }) { readFrom.remove(agentId); readAt.remove(agentId); _options.update { it - agentId } } // another machine's models
    }
    /** The agent is still where [client] asks: an answer, or none, from the machine before says nothing. */
    private fun stillAt(agentId: String, client: HermesClient) = clients(agentId)?.baseUrl == client.baseUrl

    /** The list we have, or the agent's if we have none or ours is old. `refresh` makes the agent re-probe its providers. */
    suspend fun load(agentId: String, refresh: Boolean = false): ModelOptions? = lock(agentId).withLock {
        clientOf(agentId)
        val old = _options.value[agentId]
        if (refresh || old == null) fetch(agentId, refresh) else if (now() - (readAt[agentId] ?: 0L) >= FRESH_MS) look(agentId) ?: old else old
    }

    /**
     * Runs while the picker is open. When Hermes's saved catalog is stale it answers with a shortened list
     * (account-gated models left out) and updates itself in the background, so ask now and once more shortly
     * after. The first answer may not take away models already on screen; the second is authoritative.
     */
    suspend fun reloadWhileOpen(agentId: String) {
        lock(agentId).withLock { fetch(agentId, mayShrink = false) }
        delay(SETTLE_MS)
        lock(agentId).withLock { fetch(agentId) }
    }

    /** Call with the agent's lock held. A failure keeps the list we have. */
    private suspend fun fetch(agentId: String, refresh: Boolean = false, mayShrink: Boolean = true): ModelOptions? {
        val client = clientOf(agentId) ?: return null
        val old = _options.value[agentId]
        val new = try {
            client.modelOptions(refresh)
        } catch (e: CancellationException) {
            throw e // the picker was closed: not a failure
        } catch (e: Exception) {
            if (!stillAt(agentId, client)) return null
            _failed.update { it + agentId }
            return old
        }
        if (!stillAt(agentId, client)) return null
        _failed.update { it - agentId }; readAt[agentId] = now(); readFrom[agentId] = client.baseUrl
        if (!mayShrink && old != null && !ids(new).containsAll(ids(old))) return withNews(old, new).also { kept -> _options.update { it + (agentId to kept) } }
        _options.update { it + (agentId to new) }
        return new
    }

    /** One look at what the agent says now, for a task that is silent or failed. Never shrinks the list on screen. */
    suspend fun look(agentId: String): ModelOptions? {
        val client = clientOf(agentId) ?: return null
        val new = try { client.modelOptions() } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
        if (!stillAt(agentId, client)) return null
        readAt[agentId] = now(); readFrom[agentId] = client.baseUrl
        _options.update { all -> val old = all[agentId]; all + (agentId to if (old != null && !ids(new).containsAll(ids(old))) withNews(old, new) else new) }
        return new
    }

    /** The list on screen kept, with what the agent says now about its own model, and about each provider's limit and allowance (either may be gone). */
    private fun withNews(old: ModelOptions, new: ModelOptions): ModelOptions {
        val named = !new.model.isNullOrBlank()
        return old.copy(model = if (named) new.model else old.model, provider = if (named) new.provider else old.provider, providers = old.providers.map { p ->
            new.providers.firstOrNull { it.slug == p.slug }.let { n -> p.copy(limit = n?.limit, usage = n?.usage, is_current = if (named) n?.is_current == true else p.is_current) }
        })
    }

    private fun ids(o: ModelOptions) = entries(o).mapTo(HashSet()) { it.provider + "/" + it.model }

    data class Entry(val model: String, val provider: String, val providerName: String, val reasoning: Boolean, val current: Boolean)

    /** What the picker shows as selected, whether or not the agent listed it. */
    data class Selected(val model: String?, val providerName: String?, val isDefault: Boolean)

    companion object {
        /** How long Hermes gets to update its own catalog before the open picker asks again. */
        const val SETTLE_MS = 6_000L
        /** A list older than this is read again when a chat opens. */
        const val FRESH_MS = 10 * 60_000L

        /**
         * Single provider slug that corresponds to the active model, or null when unknown/ambiguous.
         * When using the agent's default model and the catalog omits or blanks its top-level provider,
         * resolves the unique authenticated `is_current` provider offering that model before falling
         * back to a unique offering provider; returns null if multiple providers remain ambiguous.
         */
        fun activeProvider(o: ModelOptions?, model: String?, provider: String?): String? {
            val chosen = model?.takeIf { it.isNotBlank() }
            val id = chosen ?: o?.model?.takeIf { it.isNotBlank() }
            val explicit = (if (chosen != null) provider else o?.provider)?.takeIf { it.isNotBlank() }
            if (explicit != null) return explicit
            if (id == null || o == null) return null
            if (chosen == null) {
                val current = o.providers
                    .filter { it.authenticated && it.is_current && it.slug.isNotBlank() && id in it.models }
                    .map { it.slug }
                    .distinct()
                    .singleOrNull()
                if (current != null) return current
            }
            return entries(o).filter { it.model == id }.map { it.provider }.distinct().singleOrNull()
        }

        /** The chat's model, or the agent's default when the chat has none. */
        fun selected(o: ModelOptions?, model: String?, provider: String?): Selected {
            val chosen = model?.takeIf { it.isNotBlank() }
            val id = chosen ?: o?.model?.takeIf { it.isNotBlank() }
            val slug = activeProvider(o, model, provider)
            return Selected(id, slug?.let { s -> o?.providers?.firstOrNull { it.slug == s }?.name ?: s }, chosen == null)
        }

        /**
         * WRITE-4: of the models used last ([AgentConfig.recent][app.talaria.data.AgentConfig.recent]) the first three that the agent lists now, each with its provider's name where
         * another one has that model too. A model without thinking has no level.
         */
        fun recent(o: ModelOptions?, used: List<app.talaria.run.ModelChoice>): List<Recent> = entries(o).let { all ->
            used.mapNotNull { c ->
                val same = all.filter { it.model == c.model }
                val e = if (c.provider != null) same.firstOrNull { it.provider == c.provider } else same.singleOrNull()
                e?.let { Recent(c.copy(provider = it.provider, effort = c.effort.takeIf { _ -> it.reasoning }), it.reasoning, it.providerName.takeIf { same.size > 1 }) }
            }.distinctBy { it.choice }.take(3)
        }
        data class Recent(val choice: app.talaria.run.ModelChoice, val reasoning: Boolean, val providerName: String?)

        /** Authenticated providers' models, the agent's current provider first. */
        fun entries(o: ModelOptions?): List<Entry> {
            o ?: return emptyList()
            return o.providers.filter { it.authenticated && it.models.isNotEmpty() }
                .sortedByDescending { it.is_current || it.slug == o.provider }
                .flatMap { p ->
                    p.models.map { m -> Entry(m, p.slug, p.name ?: p.slug, p.capabilities[m]?.reasoning ?: true, (p.is_current || p.slug == o.provider) && m == o.model) }
                }.distinctBy { it.provider + "/" + it.model }
        }

        /** The provider [s] went out with. */
        fun wentWith(s: app.talaria.run.RunUi, o: ModelOptions?) = s.requestedProvider ?: s.requestedModel?.let { providerFor(o, it) }
        /** What its agent reports about that provider, whatever has been picked since: for its card and its notice. */
        fun limitOf(s: app.talaria.run.RunUi, o: ModelOptions?) = limit(o, wentWith(s, o))

        /**
         * What the agent reports about the provider's limit. Evidence, not proof (recorded from a real Hermes): it can be old,
         * and Hermes makes up a time when it has none. Such a time has fractions of a second and isn't shown.
         */
        fun limit(o: ModelOptions?, provider: String?, now: Long = System.currentTimeMillis()): app.talaria.run.ModelLimit? {
            val p = o?.providers?.firstOrNull { it.slug == (provider?.takeIf { s -> s.isNotBlank() } ?: o.provider) } ?: return null
            val limit = p.limit ?: return null
            val at = (limit["resets_at"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { iso -> runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }.getOrNull() }
            val name = if (p.slug == "openai-codex") "ChatGPT" else app.talaria.run.Failure.plain(p.name ?: p.slug)?.take(30) ?: "The model"
            return app.talaria.run.ModelLimit(name, at?.takeIf { it.nano == 0 && it.toEpochMilli() > now }?.toEpochMilli(), limit.toString())
        }

        /** One soft line under a provider in the picker, from what was read anyway. A time that has passed, or that Hermes made up, says nothing. */
        fun limitLine(o: ModelOptions?, provider: String?, now: Long = System.currentTimeMillis()): String? {
            val raw = o?.providers?.firstOrNull { it.slug == provider && it.slug.isNotBlank() }?.limit ?: return null
            if (raw.containsKey("resets_at")) return limit(o, provider, now)?.resetsAtMs?.let { "Limit reached · resets ${app.talaria.run.Failure.moment(it)}" }
            val models = raw["models"] as? kotlinx.serialization.json.JsonObject ?: return null
            val later = models.values.count { v -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }?.let { it.nano == 0 && it.toEpochMilli() > now } == true }
            return when (later) { 0 -> null; 1 -> "Limit reached for 1 model"; else -> "Limit reached for $later models" }
        }

        /**
         * #54: how much of a provider's allowance is spent, as Hermes last read it: "Session 76% used, resets 14:30 · Weekly
         * 12% used". The reset time only for a window at least half spent. A hint, never a block. Null when it says nothing.
         */
        fun usageLine(o: ModelOptions?, provider: String?, now: Long = System.currentTimeMillis()): String? {
            fun at(s: String?) = s?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
            // A window that has reset since Hermes read it says nothing about now.
            val windows = o?.providers?.firstOrNull { it.slug == provider && it.slug.isNotBlank() }?.usage?.windows.orEmpty()
                .filter { w -> w.used_percent != null && at(w.resets_at)?.let { it > now } != false }
            if (windows.isEmpty()) return null
            return windows.joinToString(" · ") { w ->
                val pct = kotlin.math.floor(w.used_percent!!.coerceIn(0.0, 100.0)).toInt() // 100% only once it is reached
                val reset = at(w.resets_at)?.takeIf { pct >= 50 }
                (w.label?.takeIf { it.isNotBlank() }?.let { "$it " } ?: "") + "$pct% used" + (reset?.let { ", resets ${app.talaria.run.Failure.moment(it)}" } ?: "")
            }
        }

        /** The provider that offers [model], if only one does. */
        fun providerFor(o: ModelOptions?, model: String): String? = entries(o).filter { it.model == model }.map { it.provider }.distinct().singleOrNull()

        /** Whether the agent offers Fast for exactly this model at this provider. Null: its list doesn't say (not in yet, or without that model for now). */
        fun fast(o: ModelOptions?, model: String?, provider: String?): Boolean? =
            o?.providers?.firstOrNull { it.authenticated && it.slug == provider && model in it.models }?.capabilities?.get(model)?.fast

        /**
         * [c] as it is sent: a model known without its provider (an older chat's) goes with the provider that offers it, if only
         * one does. With more, or while the agent's list ([o]) isn't in, none is named and Hermes uses its own. A provider that is known is
         * never changed here, whatever the list says: it can leave models out for a while, and another provider may cost money.
         * Fast goes along unless the list says that it isn't offered for this pair any more.
         */
        fun sendable(o: ModelOptions?, c: app.talaria.run.ModelChoice): app.talaria.run.ModelChoice {
            val to = if (!c.provider.isNullOrBlank()) c else c.copy(provider = c.model?.let { providerFor(o, it) })
            return if (to.fast && fast(o, to.model, to.provider) == false) to.copy(fast = false) else to
        }

        /**
         * The owner's bug (6 Dec): one quiet line above the box when the chosen provider (null: the agent's own) reports a window
         * at 90% or more: "ChatGPT allowance 92% used, resets today 14:30"; spent, in a limit's words before anything is sent.
         * A window that has reset since Hermes read it says nothing. Null below 90%.
         */
        fun allowanceLine(o: ModelOptions?, model: String?, provider: String?, now: Long = System.currentTimeMillis()): String? {
            // The provider in use, as the picker shows it: a model chosen without a provider is the one that offers it, if only one does.
            val chosen = model?.takeIf { it.isNotBlank() }
            val main = o?.provider?.takeIf { it.isNotBlank() } // an agent can report a blank one: no main route to speak of
            val slug = (if (chosen != null) provider?.takeIf { it.isNotBlank() } else main)
                ?: chosen?.let { m -> entries(o).filter { it.model == m }.map { it.provider }.distinct().singleOrNull() }
            // Hermes 0.23.5 tries its main route first: its allowance spent stops another model too (also one whose provider isn't clear).
            if (slug != main) main?.let { line(o, it, now) }?.takeIf { "limit is reached" in it }?.let { return "$it Picking another model doesn't get round it on this Hermes version." }
            return slug?.let { line(o, it, now) }
        }

        private fun line(o: ModelOptions?, slug: String, now: Long): String? {
            fun at(s: String?) = s?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
            val p = o?.providers?.firstOrNull { it.slug == slug } ?: return null
            // The account's windows that haven't reset since Hermes read them (one model's own window isn't the account's).
            val ws = p.usage?.windows.orEmpty().filter { it.used_percent != null && it.scope != "model" && at(it.resets_at)?.let { t -> t > now } != false }
            val name = if (p.slug == "openai-codex") "ChatGPT" else app.talaria.run.Failure.plain(p.name ?: p.slug)?.take(30) ?: "The model"
            val spent = ws.filter { it.used_percent!! >= 100.0 }
            if (spent.isNotEmpty()) { // usable again when the last of them resets
                val reset = spent.mapNotNull { at(it.resets_at) }.maxOrNull()?.let { app.talaria.run.Failure.moment(it, now) }
                return "$name's limit is reached." + (reset?.let { " It resets $it." } ?: "")
            }
            val w = ws.maxByOrNull { it.used_percent!! }?.takeIf { it.used_percent!! >= 90.0 } ?: return null
            val pct = kotlin.math.floor(w.used_percent!!).toInt().coerceAtMost(99)
            return "$name allowance $pct% used" + (at(w.resets_at)?.let { ", resets ${app.talaria.run.Failure.moment(it, now)}" } ?: "")
        }

        /** What is said about a provider's allowance: a limit that is reached, else how much is spent. */
        fun statusLine(o: ModelOptions?, provider: String?): String? = limitLine(o, provider) ?: usageLine(o, provider)

        /** #142: the chat's provider (the agent's own when it has none) has its own address: it may be a model switcher worth asking. */
        fun switchable(o: ModelOptions?, provider: String?): Boolean {
            val slug = provider?.takeIf { it.isNotBlank() } ?: o?.provider
            return o?.providers?.firstOrNull { it.slug == slug }?.api_url?.isNotBlank() == true
        }

        /** #142: a model's name as the live line says it: "glimmer-1.5" is "Glimmer 1.5"; other names keep their shape, capitalised. */
        fun loadLabel(model: String): String {
            val n = shortName(model)
            val versioned = Regex("^([A-Za-z]+)-(\\d+(?:\\.\\d+)*)$").matchEntire(n)
            return (versioned?.let { "${it.groupValues[1]} ${it.groupValues[2]}" } ?: n).replaceFirstChar { it.uppercaseChar() }
        }

        /** Short display name: "anthropic/claude-sonnet-5-5" → "claude-sonnet-5-5". */
        fun shortName(model: String?): String = model?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Default model"
    }
}
