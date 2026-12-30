package app.talaria.data

import android.content.Context
import androidx.datastore.core.DataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.booleanOrNull
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.datastore.preferences.core.MutablePreferences
import app.talaria.api.HermesJson
import app.talaria.helpers.HelperBook

private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "talaria")

/**
 * Everything the phone keeps besides the cache: the agent list, encrypted keys, followed tasks,
 * the last agent used, unread marks, unsent typing and app settings. DataStore, excluded from backup.
 */
class AppStore(private val ds: DataStore<Preferences>, private val cipher: SecretCipher) {
    constructor(context: Context, cipher: SecretCipher) : this(context.store, cipher)

    // #118: encrypted local links between two independent chats. No agent calls.
    /** Opened again only when the projects themselves changed (this store also holds settings, drafts, counts), and never on the screen's thread. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val projectShelf: Flow<ProjectShelf> get() = prefs.map { ProjectRecords.raw(it) }.distinctUntilChanged().transformLatest { raw ->
        var shelf = ProjectRecords.shelf(raw, cipher); emit(shelf)
        // The key store may only have refused for a moment: what couldn't be opened is tried again a few times, while someone is looking.
        for (wait in OPEN_AGAIN_MS) { if (shelf.unreadable.isEmpty()) break; delay(wait); shelf = ProjectRecords.shelf(raw, cipher); emit(shelf) }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
    val projects: Flow<List<LocalProject>> get() = projectShelf.map { it.projects }
    suspend fun saveProject(project: LocalProject) = ds.edit { p ->
        val ids = (decode(p[agentsKey], agentList) ?: emptyList()).map { it.id }.toSet()
        require(project.chats.all { it.agentId in ids })
        ProjectRecords.save(p, project, cipher)
    }
    suspend fun setProjectDecisions(id: String, decisions: String) = ds.edit { p ->
        val project = ProjectRecords.one(p, cipher, id)
        ProjectRecords.save(p, project.copy(decisions = decisions), cipher)
    }
    suspend fun removeProject(id: String) = ds.edit { p -> ProjectRecords.drop(p, { it.id == id }) }
    /** Those that couldn't be read: each is tried once more here, and only what still can't be read goes. */
    suspend fun removeProjects(ids: Set<String>) = ds.edit { p -> ProjectRecords.dropDamaged(p, ids, cipher) }

    private val agentsKey = stringPreferencesKey("agents_v1")
    private val runsKey = stringPreferencesKey("active_runs_v1")
    private val lastAgentKey = stringPreferencesKey("last_agent")
    private val savedTabKey = stringPreferencesKey("saved_tab")
    /** #159: how often each agent was sent something, for the order of the shortcuts on the app's icon. */
    private val usesKey = stringPreferencesKey("agent_uses_v1")
    private val unreadKey = stringPreferencesKey("unread_v1")
    /** #56: chats the owner marked unread themselves: only opening them clears that, not a count read later. */
    private val markedKey = stringPreferencesKey("marked_unread_v1")
    /** #193: how the tasks of unread chats ended: an entry goes with its chat's unread mark. */
    private val endingsKey = stringPreferencesKey("endings_v1")
    private val endingMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), Ending.Kept.serializer())
    /** OUT-2: by agent, the last look at its scheduled jobs. */
    private val jobLooksKey = stringPreferencesKey("job_looks_v1")
    private val jobLookMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), JobLook.serializer())
    private val countsKey = stringPreferencesKey("counts_v1")
    private val settingsKey = stringPreferencesKey("settings_v1")
    private val pushKey = stringPreferencesKey("push_v1")
    private val deviceKey = stringPreferencesKey("device_id")
    private val undeliveredKey = stringPreferencesKey("undelivered_v1")
    /** #108: follow-ups kept back, by chat key: a map of its own, so no chat's key can be taken for one. */
    private val heldKey = stringPreferencesKey("held_v1")
    private val keptRepliesKey = stringPreferencesKey("kept_replies_v1")
    private val addedKey = stringPreferencesKey("added_v1")
    /** #222: helpers still at work, and those whose end was said. */
    private val helpersKey = stringPreferencesKey("helpers_v1")
    /** #181: superseded duplicate user row keys from automatic compression retries, by chat key. */
    private val deferredRowsKey = stringPreferencesKey("deferred_rows_v1")
    /** CMP-1: missed approvals the owner has dismissed, by chat key: the steps' ids, never what they were. */
    private val missedSeenKey = stringPreferencesKey("missed_seen_v1")
    private val jobRunsKey = stringPreferencesKey("job_runs_v2")
    private val draftsKey = stringPreferencesKey("drafts_v1")
    private val forksKey = stringPreferencesKey("forks_v1")
    private val copiesKey = stringPreferencesKey("copies_v1")
    private val forkKeepersKey = stringPreferencesKey("fork_keepers_v1")
    /** #132: which notices the owner wants: its own key, so nothing else written can change it, nor it anything else. */
    private val notifyKey = stringPreferencesKey("notify_v1")
    private val addedMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), ListSerializer(app.talaria.history.AddedWords.serializer()))
    private val keptMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), KeptReply.serializer())
    private val stringMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), String.serializer())
    private val stringSetMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), SetSerializer(String.serializer()))
    private val KEPT_COUNTS = 500
    companion object {
        /** The owner's own unread marks kept at most: the newest. */
        const val KEPT_MARKS = 200
        /** Settings that can't be read: locked, at once, when read and when another setting is written over them. */
        private val LOCKED = AppSettings(appLock = true, lockAfterS = 0)
        /** Storage that could not be read is read again after this long. */
        const val READ_AGAIN_MS = 5_000L
        private val OPEN_AGAIN_MS = listOf(1_000L, 4_000L, 15_000L)

        /** A read that failed is tried again a little later, never given up on: what was saved mustn't count as nothing. */
        suspend fun <T> untilRead(againMs: Long = READ_AGAIN_MS, read: suspend () -> T): T {
            while (true) { try { return read() } catch (_: java.io.IOException) { delay(againMs) } }
        }
    }
    private val countMap = kotlinx.serialization.builtins.MapSerializer(String.serializer(), Int.serializer())
    private fun keyFor(agentId: String) = stringPreferencesKey("key_$agentId")

    private val agentList = ListSerializer(AgentConfig.serializer())
    private val stringSet = SetSerializer(String.serializer())

    /** What the screens watch. */
    private val prefs: Flow<Preferences> get() = ds.data.retryWhen { e, _ -> (e is java.io.IOException).also { if (it) delay(READ_AGAIN_MS) } }

    /**
     * Storage that can't be read while the app runs keeps what was known and is read again a little later. At a start it
     * still fails ([agentsNow]): with no agents known, the app would only offer to set one up again, over what can't be read.
     */
    val agents: Flow<List<AgentConfig>> = prefs.map { p -> decode(p[agentsKey], agentList) ?: emptyList() }
    val lastAgentId: Flow<String?> = prefs.map { it[lastAgentKey] }
    val agentUses: Flow<Map<String, Int>> = prefs.map { decode(it[usesKey], countMap) ?: emptyMap() }
    val unread: Flow<Set<String>> = prefs.map { decode(it[unreadKey], stringSet) ?: emptySet() }
    /** The unread chats and how their tasks ended, always of one moment. Opened again only when one of the two changed. */
    val news: Flow<News> = prefs.map { it[unreadKey] to it[endingsKey] }.distinctUntilChanged().map { (u, e) ->
        News(decode(u, stringSet) ?: emptySet(), decode(e, endingMap).orEmpty().mapValues { (_, k) -> Ending(k.how, k.atMs, k.line?.let { cipher.decrypt(it) }, k.approvals, k.questions) })
    }.flowOn(Dispatchers.IO)
    /** Settings that exist but can't be read count as locked, and so does storage that can't be read at all. */
    val settings: Flow<AppSettings> = ds.data.map { p -> settingsIn(p[settingsKey]) }
        .retryWhen { e, _ -> (e is java.io.IOException).also { if (it) { emit(LOCKED); delay(READ_AGAIN_MS) } } }

    // The lenient reader takes `"appLock": null` (or any non-true/false it can't use) for its default, the lock off: here that is unreadable.
    // Only the lock is taken as locked then: colours and the rest are still read, so the next save keeps them.
    private fun settingsIn(raw: String?): AppSettings {
        raw ?: return AppSettings()
        val o = runCatching { HermesJson.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return LOCKED
        val lock = o["appLock"] as? kotlinx.serialization.json.JsonPrimitive
        if (o["appLock"] == null || (lock != null && !lock.isString && lock.booleanOrNull != null)) return decode(raw, AppSettings.serializer()) ?: LOCKED
        return decode(kotlinx.serialization.json.JsonObject(o - "appLock").toString(), AppSettings.serializer())?.copy(appLock = true, lockAfterS = 0) ?: LOCKED
    }

    suspend fun agentsNow(): List<AgentConfig> = ds.data.map { p -> decode(p[agentsKey], agentList) ?: emptyList() }.first()

    /** Saved agent ids, or null if `agents_v1` is present but cannot be decoded (never treat unreadable as empty). */
    suspend fun agentIdsOrNull(): Set<String>? = ds.data.first().let { p ->
        val raw = p[agentsKey] ?: return@let emptySet()
        decode(raw, agentList)?.map { it.id }?.toSet()
    }

    suspend fun upsertAgent(agent: AgentConfig, apiKey: String?) {
        ds.edit { p ->
            val list = decode(p[agentsKey], agentList) ?: emptyList()
            val next = if (list.any { it.id == agent.id }) list.map { if (it.id == agent.id) agent.copy(fastChats = it.fastChats, levels = it.levels, levelsFromMs = it.levelsFromMs, recent = it.recent) else it } else list + agent // #159: a form holds its chats as they were when it opened
            p[agentsKey] = HermesJson.encodeToString(agentList, next)
            if (!apiKey.isNullOrBlank()) p[keyFor(agent.id)] = cipher.encrypt(apiKey.trim())
        }
    }

    suspend fun updateAgent(id: String, change: (AgentConfig) -> AgentConfig) {
        ds.edit { p ->
            val list = decode(p[agentsKey], agentList) ?: return@edit
            p[agentsKey] = HermesJson.encodeToString(agentList, list.map { if (it.id == id) change(it) else it })
        }
    }

    suspend fun removeAgent(id: String) {
        ds.edit { p ->
            val list = decode(p[agentsKey], agentList) ?: emptyList()
            p[agentsKey] = HermesJson.encodeToString(agentList, list.filterNot { it.id == id })
            p.remove(keyFor(id))
            // Its addresses, also one it had before, go from the Run now record too: only those of the agents still here stay.
            val rest = list.filterNot { it.id == id }
            if (rest.isEmpty()) p.remove(jobRunsKey)
            else decode(p[jobRunsKey], stringMap)?.let { r -> p[jobRunsKey] = HermesJson.encodeToString(stringMap, r.filterKeys { k -> rest.any { k.startsWith("${it.baseUrl}|") } }) }
            ProjectRecords.drop(p, { record -> record.chats.any { it.agentId == id } }, { "\"$id\"" in it || list.all { a -> a.id == id } })
            // One that can't be read goes if it names the agent anywhere: nothing of a removed agent's stays.
            putRuns(p, runsIn(p).filterNot { it.agentId == id }) { "\"$id\"" in it.toString() }
            if (p[lastAgentKey] == id) p.remove(lastAgentKey)
            decode(p[usesKey], countMap)?.let { u -> p[usesKey] = HermesJson.encodeToString(countMap, u - id) }
            decode(p[keptRepliesKey], keptMap)?.let { k -> p[keptRepliesKey] = HermesJson.encodeToString(keptMap, k.filterKeys { !it.startsWith("$id/") }) }
            decode(p[helpersKey], HelperBook.serializer())?.let { b -> putHelpers(p, b.without { it.agent == id }.let { w -> w.copy(told = w.told.filterNot { it.startsWith("$id/") }) }) }
            decode(p[addedKey], addedMap)?.let { a -> p[addedKey] = HermesJson.encodeToString(addedMap, a.filterKeys { !it.startsWith("$id/") }) }
            decode(p[deferredRowsKey], stringSetMap)?.let { d -> p[deferredRowsKey] = HermesJson.encodeToString(stringSetMap, d.filterKeys { !it.startsWith("$id/") }) }
            decode(p[missedSeenKey], stringSetMap)?.let { d -> p[missedSeenKey] = HermesJson.encodeToString(stringSetMap, d.filterKeys { !it.startsWith("$id/") }) }
            putDrafts(p, draftsIn(p).filterKeys { !it.startsWith("$id/") }) { it.startsWith("$id/") }
            // Unsent words, counts and unread marks of its chats: nothing of a removed agent's stays on the phone.
            for (key in listOf(undeliveredKey, heldKey)) decode(p[key], stringMap)?.let { u -> p[key] = HermesJson.encodeToString(stringMap, u.filterKeys { !it.startsWith("$id/") }) }
            decode(p[countsKey], countMap)?.let { c -> p[countsKey] = HermesJson.encodeToString(countMap, c.filterKeys { !it.startsWith("$id/") }) }
            decode(p[forksKey], stringMap)?.let { f -> p[forksKey] = HermesJson.encodeToString(stringMap, f.filterKeys { !it.startsWith("$id/") }) }
            decode(p[copiesKey], stringMap)?.let { c -> p[copiesKey] = HermesJson.encodeToString(stringMap, c.filterKeys { !it.startsWith("$id/") }) }
            decode(p[forkKeepersKey], stringSet)?.let { k -> p[forkKeepersKey] = HermesJson.encodeToString(stringSet, k - id) }
            p[notifyKey]?.let { raw ->
                val n = decode(raw, app.talaria.notify.NotifyPrefs.serializer())
                if (n != null) {
                    if (id in n.mutedAgents) p[notifyKey] = HermesJson.encodeToString(app.talaria.notify.NotifyPrefs.serializer(), n.copy(mutedAgents = n.mutedAgents - id))
                } else if ("\"$id\"" in raw || list.all { it.id == id }) p.remove(notifyKey)
            }
            for (key in listOf(unreadKey, markedKey)) decode(p[key], stringSet)?.let { set -> p[key] = HermesJson.encodeToString(stringSet, set.filterNot { it.startsWith("$id/") }.toSet()) }
            trimEndings(p)
            decode(p[jobLooksKey], jobLookMap)?.let { l -> p[jobLooksKey] = HermesJson.encodeToString(jobLookMap, l - id) }
            // #118: its playbooks too (one that can't be read, if it names the agent anywhere).
            if (p[playbooksKey] != null) putPlaybooks(p, drop = { "\"$id\"" in it.toString() }) { all -> all.filterNot { it.agentId == id } }
            if (list.all { it.id == id }) { p.remove(aside(draftsKey)); p.remove(aside(runsKey)); p.remove(aside(playbooksKey)) } // whose they are can't be told: with the last agent
        }
    }

    /**
     * The key, but only if the agent is still saved with [baseUrl]. The address and key are written in
     * one edit, so a client built for an old address can never pick up a newly saved key.
     */
    suspend fun apiKeyFor(agentId: String, baseUrl: String): String? {
        val p = ds.data.first()
        val agent = decode(p[agentsKey], agentList)?.firstOrNull { it.id == agentId } ?: return null
        if (agent.baseUrl != baseUrl) return null
        return p[keyFor(agentId)]?.let { cipher.decrypt(it) }
    }

    suspend fun hasKey(agentId: String): Boolean = ds.data.first()[keyFor(agentId)] != null

    /** The agent something was just sent to: the last one used, and used once more. Not [used]: only picked for next time. */
    suspend fun setLastAgent(id: String, used: Boolean = true) = ds.edit { p ->
        p[lastAgentKey] = id
        if (!used) return@edit
        val uses = decode(p[usesKey], countMap) ?: emptyMap()
        p[usesKey] = HermesJson.encodeToString(countMap, uses + (id to (uses[id] ?: 0) + 1))
    }

    /** 1.12.0 (#195): the tab of Saved last used, by its name. */
    val savedTab: Flow<String?> = prefs.map { it[savedTabKey] }
    suspend fun setSavedTab(name: String) = ds.edit { it[savedTabKey] = name }

    // ---- followed tasks ----
    suspend fun activeRuns(): List<ActiveRun> = runsIn(ds.data.first())

    suspend fun putRun(run: ActiveRun) = ds.edit { p -> putRuns(p, runsIn(p).filterNot { it.localId == run.localId } + run) }

    /**
     * Every attachment that belongs to something, seen at one moment: what changes hands meanwhile is in it either way.
     * A draft or a task that can't be read keeps every file it names in a `files` list; one that isn't JSON at all names none.
     */
    suspend fun attachedIds(): Set<String> = ds.data.first().let { p ->
        HashSet<String>().also { ids -> listOf(draftsKey, runsKey).forEach { k -> named(parsed(p[k]), ids); asideIn(p, k).forEach { named(parsed(it), ids) } } }
    }
    private fun named(e: JsonElement?, into: MutableSet<String>) {
        when (e) {
            is JsonObject -> e.forEach { (k, v) ->
                if (k == "files" && v is JsonArray) v.forEach { f -> ((f as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.let { into += it.content } }
                named(v, into)
            }
            is JsonArray -> e.forEach { named(it, into) }
            else -> Unit
        }
    }

    /**
     * Words leave the box or come back into it, in one write: they always belong to exactly one place. [from]: where they waited
     * outside the box; false if they have gone from there or changed meanwhile, and then nothing was written. [hold]:
     * (chat, words) kept back from the box (#108), after any kept back before.
     */
    suspend fun moveSend(put: ActiveRun?, remove: Set<String>, drafts: Map<String, ChatDraft>, from: Waiting? = null, hold: Pair<String, String>? = null): Boolean {
        var still = true
        ds.edit { p ->
            val waiting = decode(p[undeliveredKey], stringMap) ?: emptyMap()
            val held = decode(p[heldKey], stringMap) ?: emptyMap()
            still = when (from) { null -> true; is Waiting.Undelivered -> waiting[from.chat] == from.text; is Waiting.Held -> held[from.chat] == from.text }
            if (!still) return@edit // another tap has had those words, or more were kept back since they were read
            putRuns(p, runsIn(p).filterNot { it.localId == put?.localId || it.localId in remove } + listOfNotNull(put))
            putDrafts(p, drafts)
            when (from) {
                is Waiting.Undelivered -> p[undeliveredKey] = HermesJson.encodeToString(stringMap, waiting - from.chat)
                is Waiting.Held -> p[heldKey] = HermesJson.encodeToString(stringMap, held - from.chat)
                null -> Unit
            }
            addHeld(p, hold)
        }
        return still
    }

    /** Swap a finished run for its follow-up in a single write. [undelivered]: (chat, words) that didn't reach it, saved in that write. */
    suspend fun replaceRun(oldLocalId: String, next: ActiveRun, undelivered: Pair<String, String>? = null, added: Pair<String, List<app.talaria.history.AddedWords>>? = null) = ds.edit { p ->
        putRuns(p, runsIn(p).filterNot { it.localId == oldLocalId || it.localId == next.localId } + next)
        addUndelivered(p, undelivered)
        added?.let { (chat, l) -> putAdded(p, chat, l) }
    }

    /** [held]: (chat, words) of a follow-up kept back (#108), after any kept back before it, in the same write. */
    suspend fun removeRun(localId: String, undelivered: Pair<String, String>? = null, held: Pair<String, String>? = null, added: Pair<String, List<app.talaria.history.AddedWords>>? = null) = ds.edit { p ->
        added?.let { (chat, l) -> putAdded(p, chat, l) }
        if (p[runsKey] != null) putRuns(p, runsIn(p).filterNot { it.localId == localId })
        addUndelivered(p, undelivered)
        addHeld(p, held)
    }
    /** After any still waiting for "Send now?": those are the owner's until sent or dismissed. */
    private fun addUndelivered(p: MutablePreferences, u: Pair<String, String>?) {
        val (chat, words) = u ?: return
        putUndelivered(p, chat to Drafts.joined(decode(p[undeliveredKey], stringMap)?.get(chat).orEmpty(), words))
    }
    private fun addHeld(p: MutablePreferences, h: Pair<String, String>?) {
        val (chat, words) = h ?: return
        val m = decode(p[heldKey], stringMap) ?: emptyMap()
        p[heldKey] = HermesJson.encodeToString(stringMap, m + (chat to Drafts.joined(m[chat].orEmpty(), words)))
    }

    // ---- unread marks (the API does not return them, so the phone remembers) ----
    /**
     * How many messages each chat had when the app last saw it. A chat seen for the first time is only remembered; one with
     * more since, and not [quiet] (the app's own task, the chat on screen), is unread. One write.
     */
    suspend fun noteCounts(counts: Map<String, Int>, quiet: (String) -> Boolean, seen: Boolean = false) {
        if (counts.isEmpty()) return
        ds.edit { p ->
            val known = decode(p[countsKey], countMap) ?: emptyMap()
            // A list read before the chat was seen can come in after it: a count never goes back.
            val now = if (seen) counts else counts.mapValues { (k, n) -> maxOf(known[k] ?: n, n) }
            val grew = now.filter { (k, n) -> !quiet(k) && known[k]?.let { n > it } == true }.keys
            // The newest last, so that the oldest are the ones that go. Unchanged, DataStore writes nothing.
            if (now.any { (k, n) -> known[k] != n } || known.size >= KEPT_COUNTS) // near the end of the room, the chats in use move to the end
                p[countsKey] = HermesJson.encodeToString(countMap, ((known - now.keys) + now).entries.toList().takeLast(KEPT_COUNTS).associate { it.key to it.value })
            val unread = decode(p[unreadKey], stringSet) ?: emptySet()
            val marked = decode(p[markedKey], stringSet) ?: emptySet()
            val next = if (seen) unread - (counts.keys - marked) else unread + grew
            if (next != unread) { p[unreadKey] = HermesJson.encodeToString(stringSet, next); trimEndings(p) }
        }
    }
    /** A chat that isn't unread any more has no ending either: its words don't stay on the phone. */
    private fun trimEndings(p: MutablePreferences) {
        val raw = p[endingsKey] ?: return
        val all = decode(raw, endingMap) ?: return p.remove(endingsKey).let { }
        val unread = decode(p[unreadKey], stringSet) ?: emptySet()
        if (all.keys.any { it !in unread }) p[endingsKey] = HermesJson.encodeToString(endingMap, all.filterKeys { it in unread })
    }
    /** Its task ended and nobody was looking: unread, and how it ended, in one write. A key store that refuses costs only the line. */
    suspend fun setEnded(chatKey: String, ending: Ending) {
        val line = ending.line?.let { try { cipher.encrypt(it) } catch (_: KeyRefused) { null } }
        ds.edit { p ->
            if (decode(p[agentsKey], agentList).orEmpty().none { chatKey.startsWith("${it.id}/") }) return@edit // removed meanwhile
            p[unreadKey] = HermesJson.encodeToString(stringSet, (decode(p[unreadKey], stringSet) ?: emptySet()) + chatKey)
            p[endingsKey] = HermesJson.encodeToString(endingMap, (decode(p[endingsKey], endingMap) ?: emptyMap()) + (chatKey to Ending.Kept(ending.how, ending.atMs, line, ending.approvals, ending.questions)))
        }
    }
    /** "Clear saved chat previews", or [of] chats that are gone: what a reply began with goes too, how each task ended stays. */
    suspend fun forgetEndingLines(of: (String) -> Boolean = { true }) = ds.edit { p -> decode(p[endingsKey], endingMap)?.let { all -> p[endingsKey] = HermesJson.encodeToString(endingMap, all.mapValues { if (of(it.key)) it.value.copy(line = null) else it.value }) } }

    // ---- OUT-2: the last look at each agent's scheduled jobs ([app.talaria.jobs.FailedJobs]) ----
    val jobLooks: Flow<Map<String, JobLook>> = prefs.map { it[jobLooksKey] }.distinctUntilChanged().map { decode(it, jobLookMap) ?: emptyMap() }
    /** In one step. Null from [change]: nothing is written, and false. Nothing is kept for an agent that isn't there. */
    suspend fun editJobLook(agentId: String, change: (JobLook?) -> JobLook?): Boolean {
        var done = false
        ds.edit { p ->
            done = false
            if (decode(p[agentsKey], agentList).orEmpty().none { it.id == agentId }) return@edit
            val all = decode(p[jobLooksKey], jobLookMap) ?: emptyMap()
            val next = change(all[agentId])
            done = next != null
            if (next != null && next != all[agentId]) p[jobLooksKey] = HermesJson.encodeToString(jobLookMap, all + (agentId to next))
        }
        return done
    }
    /** #193: chats deleted or archived elsewhere, as a list asked for at [askedAt] showed: nothing in them can be read any more. One whose task ended since keeps its mark. */
    suspend fun forgetUnread(chats: Set<String>, askedAt: Long) = ds.edit { p ->
        val ends = decode(p[endingsKey], endingMap).orEmpty()
        val gone = chats.filterTo(HashSet()) { k -> ends[k].let { it == null || it.atMs < askedAt } }
        for (key in listOf(unreadKey, markedKey)) decode(p[key], stringSet)?.let { set -> (set - gone).takeIf { it != set }?.let { p[key] = HermesJson.encodeToString(stringSet, it) } }
        trimEndings(p)
    }
    /** A chat or an agent is gone: a chat made later with the same id starts afresh. */
    suspend fun forgetCounts(chatKeys: (String) -> Boolean) = ds.edit { p ->
        decode(p[countsKey], countMap)?.let { known -> p[countsKey] = HermesJson.encodeToString(countMap, known.filterKeys { !chatKeys(it) }) }
        // Its unread mark goes with it (#56), the owner's own too: nothing held for a chat that isn't there.
        for (key in listOf(unreadKey, markedKey)) decode(p[key], stringSet)?.let { set -> set.filterNot(chatKeys).toSet().takeIf { it != set }?.let { p[key] = HermesJson.encodeToString(stringSet, it) } }
        trimEndings(p)
    }
    /** [marked]: the owner's own "Mark as unread", kept until the chat is opened (set back to read). */
    suspend fun setUnread(chatKey: String, unread: Boolean, marked: Boolean = false) = ds.edit { p -> mark(p, chatKey, unread, marked) }
    /** READ-1: read now, in the same write. True: something new waited in it, not only the owner's own mark (a task that ended after that counts). */
    suspend fun takeUnread(chatKey: String): Boolean {
        var new = false
        ds.edit { p ->
            new = isNew(p, chatKey)
            mark(p, chatKey, false)
        }
        return new
    }
    suspend fun isNew(chatKey: String): Boolean = try { isNew(ds.data.first(), chatKey) } catch (_: java.io.IOException) { false }
    private fun isNew(p: Preferences, chatKey: String): Boolean {
        fun has(key: Preferences.Key<String>) = chatKey in (decode(p[key], stringSet) ?: emptySet())
        return has(unreadKey) && (!has(markedKey) || decode(p[endingsKey], endingMap)?.containsKey(chatKey) == true)
    }
    private fun mark(p: MutablePreferences, chatKey: String, unread: Boolean, marked: Boolean = false) {
        val set = decode(p[unreadKey], stringSet) ?: emptySet()
        p[unreadKey] = HermesJson.encodeToString(stringSet, if (unread) set + chatKey else set - chatKey)
        val m = decode(p[markedKey], stringSet) ?: emptySet()
        val nextMarked = if (!unread) m - chatKey else if (marked) (m - chatKey + chatKey).toList().takeLast(KEPT_MARKS).toSet() else m
        if (nextMarked != m) p[markedKey] = HermesJson.encodeToString(stringSet, nextMarked)
        if (!unread) trimEndings(p)
    }

    suspend fun undelivered(chat: String): String? = decode(ds.data.first()[undeliveredKey], stringMap)?.get(chat)
    suspend fun setUndelivered(chat: String, text: String?) = ds.edit { p ->
        val m = decode(p[undeliveredKey], stringMap) ?: emptyMap()
        p[undeliveredKey] = HermesJson.encodeToString(stringMap, if (text == null) m - chat else m + (chat to text))
    }
    private fun putUndelivered(p: MutablePreferences, u: Pair<String, String>?) { u ?: return; p[undeliveredKey] = HermesJson.encodeToString(stringMap, (decode(p[undeliveredKey], stringMap) ?: emptyMap()) + u) }
    /** Dismissed: these words, not newer ones saved for the chat meanwhile. False: they weren't there any more (sent or moved by another screen), and nothing was written. */
    suspend fun dismissUndelivered(chat: String, text: String): Boolean = dismiss(undeliveredKey, chat, text)
    private suspend fun dismiss(key: Preferences.Key<String>, chat: String, text: String): Boolean {
        var had = false
        ds.edit { p ->
            val m = decode(p[key], stringMap).orEmpty()
            had = m[chat] == text
            if (had) p[key] = HermesJson.encodeToString(stringMap, m - chat)
        }
        return had
    }

    /** #108: a chat's follow-up kept back because its task didn't finish cleanly. */
    suspend fun held(chat: String): String? = decode(ds.data.first()[heldKey], stringMap)?.get(chat)
    suspend fun dismissHeld(chat: String, text: String): Boolean = dismiss(heldKey, chat, text)
    suspend fun dropHeld(chat: String) = ds.edit { p -> decode(p[heldKey], stringMap)?.let { m -> if (chat in m) p[heldKey] = HermesJson.encodeToString(stringMap, m - chat) } }

    /** See [KeptReplies]: "chat|task", the newest 20. */
    suspend fun keptReplies(): Map<String, KeptReply> = decode(ds.data.first()[keptRepliesKey], keptMap) ?: emptyMap()
    suspend fun setKeptReply(key: String, reply: KeptReply?) = ds.edit { p ->
        val rest = (decode(p[keptRepliesKey], keptMap) ?: emptyMap()) - key
        val next = if (reply == null) rest else rest + (key to reply)
        p[keptRepliesKey] = HermesJson.encodeToString(keptMap, next.entries.toList().takeLast(20).associate { it.key to it.value })
    }
    suspend fun dropKeptReplies(prefix: String) = ds.edit { p ->
        decode(p[keptRepliesKey], keptMap)?.let { k -> p[keptRepliesKey] = HermesJson.encodeToString(keptMap, k.filterKeys { !it.startsWith(prefix) }) }
    }

    /** See [AddedMessages]: a chat's messages that were added to its tasks. [undelivered]: words among them that surely never arrived, in the same write. */
    suspend fun added(): Map<String, List<app.talaria.history.AddedWords>> = decode(ds.data.first()[addedKey], addedMap) ?: emptyMap()
    suspend fun setAdded(chat: String, all: List<app.talaria.history.AddedWords>, undelivered: String? = null) = ds.edit { p ->
        putAdded(p, chat, all)
        addUndelivered(p, undelivered?.let { chat to it })
    }
    private fun putAdded(p: MutablePreferences, chat: String, all: List<app.talaria.history.AddedWords>) {
        val rest = (decode(p[addedKey], addedMap) ?: emptyMap()) - chat
        val next = if (all.isEmpty()) rest else rest + (chat to all)
        p[addedKey] = HermesJson.encodeToString(addedMap, next.entries.toList().takeLast(100).associate { it.key to it.value })
    }

    /** See [app.talaria.helpers.OpenHelpers]. */
    suspend fun helperBook(): HelperBook = decode(ds.data.first()[helpersKey], HelperBook.serializer()) ?: HelperBook()
    suspend fun setHelperBook(book: HelperBook) { ds.edit { putHelpers(it, book) } }
    private fun putHelpers(p: MutablePreferences, b: HelperBook) { if (b == HelperBook()) p.remove(helpersKey) else p[helpersKey] = HermesJson.encodeToString(HelperBook.serializer(), b) }

    /** #181: superseded duplicate user row keys from automatic compression retries, by chat key. */
    suspend fun deferredRows(): Map<String, Set<String>> = decode(ds.data.first()[deferredRowsKey], stringSetMap) ?: emptyMap()
    /** With those saved before, which the caller may not have been able to read. */
    suspend fun addDeferredRows(chat: String, keys: Set<String>) = ds.edit { p ->
        val all = decode(p[deferredRowsKey], stringSetMap) ?: emptyMap(); val rest = all - chat
        val trimmed = (all[chat].orEmpty() + keys).toList().takeLast(500).toSet()
        val next = if (trimmed.isEmpty()) rest else rest + (chat to trimmed)
        p[deferredRowsKey] = HermesJson.encodeToString(stringSetMap, next.entries.toList().takeLast(200).associate { it.key to it.value })
    }
    suspend fun missedSeen(chat: String): Set<String> = decode(ds.data.first()[missedSeenKey], stringSetMap)?.get(chat).orEmpty()
    suspend fun setMissedSeen(chat: String, id: String) = ds.edit { p ->
        val all = decode(p[missedSeenKey], stringSetMap) ?: emptyMap()
        val next = (all - chat) + (chat to (all[chat].orEmpty() + id).toList().takeLast(50).toSet())
        p[missedSeenKey] = HermesJson.encodeToString(stringSetMap, next.entries.toList().takeLast(200).associate { it.key to it.value })
    }
    suspend fun dropDeferredRows(prefix: String) = ds.edit { p ->
        val agentPrefix = prefix.endsWith("/")
        decode(p[deferredRowsKey], stringSetMap)?.let { d ->
            p[deferredRowsKey] = HermesJson.encodeToString(stringSetMap, d.filterKeys { if (agentPrefix) !it.startsWith(prefix) else it != prefix })
        }
    }

    // ---- unsent typing (see [Drafts]) ----
    /** Unconfirmed Run now requests, see [app.talaria.jobs.JobRuns]. Changed in one step. Unreadable ones throw: that's never "none". */
    suspend fun <R> editJobRuns(change: (MutableMap<String, String>) -> R): R {
        var r: R? = null
        ds.edit { p ->
            val all = (p[jobRunsKey]?.let { HermesJson.decodeFromString(stringMap, it) } ?: emptyMap()).toMutableMap()
            r = change(all)
            p[jobRunsKey] = HermesJson.encodeToString(stringMap, all)
        }
        @Suppress("UNCHECKED_CAST") return r as R
    }

    /** #110: the id a /branch of [chat] asked for, else [make]'s, saved before it is sent ([app.talaria.chat.Forks]). */
    suspend fun forkId(chat: String, make: () -> String): String {
        var id = ""
        ds.edit { p ->
            val all = decode(p[forksKey], stringMap) ?: emptyMap()
            id = all[chat] ?: make().also { p[forksKey] = HermesJson.encodeToString(stringMap, all + (chat to it)) }
        }
        return id
    }
    /** [agentId]'s chats whose saved id is among [ids], which Hermes has listed: those copies are known to be there. */
    suspend fun forgetListedForks(agentId: String, ids: Collection<String>) {
        fun theirs(all: Map<String, String>) = all.filter { (k, v) -> k.startsWith("$agentId/") && v in ids }.keys
        if (theirs(decode(ds.data.first()[forksKey], stringMap) ?: return).isEmpty()) return // most lists: nothing written
        ds.edit { p -> decode(p[forksKey], stringMap)?.let { all ->
            val there = theirs(all)
            p[forksKey] = HermesJson.encodeToString(stringMap, all - there)
            there.forEach { keepCopy(p, it, all.getValue(it)) } // #159: that chat has a copy, whose making had gone without an answer
        } }
    }
    /** Agents seen keeping the id a /branch asked for (else naming the copy themselves). */
    suspend fun keepsForkIds(agentId: String): Boolean = decode(ds.data.first()[forkKeepersKey], stringSet)?.contains(agentId) == true
    suspend fun setKeepsForkIds(agentId: String, keeps: Boolean) = ds.edit { p ->
        val all = decode(p[forkKeepersKey], stringSet) ?: emptySet()
        p[forkKeepersKey] = HermesJson.encodeToString(stringSet, if (keeps) all + agentId else all - agentId)
    }
    /** That one only: not one a newer /branch asked for meanwhile. */
    suspend fun clearFork(chat: String, id: String, copy: String? = null) = ds.edit { p ->
        decode(p[forksKey], stringMap)?.takeIf { it[chat] == id }?.let { p[forksKey] = HermesJson.encodeToString(stringMap, it - chat) }
        if (copy != null) keepCopy(p, chat, copy)
    }

    /** #159: the copy made of a chat not started in Talaria, by the original's key: ids only. It goes with its agent and with either chat. */
    val copies: Flow<Map<String, String>> = prefs.map { p -> copiesIn(p) }.distinctUntilChanged()
    suspend fun copyOf(chat: String): String? = copiesIn(ds.data.first())[chat]
    /** That one only: the agent has said it isn't there any more. */
    suspend fun dropCopy(chat: String, id: String) = ds.edit { p -> copiesIn(p).takeIf { it[chat] == id }?.let { p[copiesKey] = HermesJson.encodeToString(stringMap, it - chat) } }
    private fun copiesIn(p: Preferences): Map<String, String> = decode(p[copiesKey], stringMap) ?: emptyMap()
    /** Not for an agent removed meanwhile. */
    private fun keepCopy(p: androidx.datastore.preferences.core.MutablePreferences, chat: String, copy: String) {
        if (decode(p[agentsKey], agentList)?.none { it.id == chat.substringBefore('/') } == true) return
        p[copiesKey] = HermesJson.encodeToString(stringMap, (copiesIn(p) - chat + (chat to copy)).entries.toList().takeLast(500).associate { it.key to it.value })
    }

    suspend fun drafts(): Map<String, ChatDraft> = draftsIn(ds.data.first())
    suspend fun setDrafts(all: Map<String, ChatDraft>) { ds.edit { putDrafts(it, all) } }
    /** A deleted chat's draft, also one that can't be read, and its tasks that can't be read (any naming its agent and its id). */
    suspend fun dropChat(chat: String) {
        val (agent, session) = chat.substringBefore('/') to chat.substringAfter('/')
        ds.edit { p ->
            ProjectRecords.drop(p, { record -> record.chats.any { it.agentId == agent && it.sessionId == session } }, { "\"$agent\"" in it && "\"$session\"" in it })
            if (p[draftsKey] != null) putDrafts(p, draftsIn(p) - chat) { it == chat }
            if (p[runsKey] != null) putRuns(p, runsIn(p)) { e -> e.toString().let { "\"$agent\"" in it && "\"$session\"" in it } }
            decode(p[agentsKey], agentList)?.takeIf { l -> l.any { it.id == agent && (session in it.fastChats || session in it.levels) } }?.let { l -> p[agentsKey] = HermesJson.encodeToString(agentList, l.map { if (it.id == agent) it.copy(fastChats = it.fastChats - session, levels = it.levels - session) else it }) }
            decode(p[forksKey], stringMap)?.takeIf { chat in it }?.let { f -> p[forksKey] = HermesJson.encodeToString(stringMap, f - chat) }
            copiesIn(p).let { c -> c.filterNot { (k, v) -> k == chat || (v == session && k.startsWith("$agent/")) }.takeIf { it.size < c.size } }?.let { p[copiesKey] = HermesJson.encodeToString(stringMap, it) }
            decode(p[helpersKey], HelperBook.serializer())?.let { b -> putHelpers(p, b.without { it.agent == agent && it.chat == session }) }
            decode(p[deferredRowsKey], stringSetMap)?.takeIf { chat in it }?.let { d -> p[deferredRowsKey] = HermesJson.encodeToString(stringSetMap, d - chat) }
            decode(p[missedSeenKey], stringSetMap)?.takeIf { chat in it }?.let { d -> p[missedSeenKey] = HermesJson.encodeToString(stringSetMap, d - chat) }
        }
    }

    // ---- drafts and followed tasks, one by one ----
    /*
     * One that can't be read (damaged, or written by a newer version) is left out, never all of them, and every write keeps
     * it as it was. A whole list that can't be read is kept aside ([aside]). What they name stays theirs ([attachedIds]).
     */
    private fun parsed(raw: String?): JsonElement? = raw?.let { runCatching { HermesJson.parseToJsonElement(it) }.getOrNull() }
    private fun <T> one(ser: KSerializer<T>, e: JsonElement): T? = runCatching { HermesJson.decodeFromJsonElement(ser, e) }.getOrNull()
    private fun draftsIn(p: Preferences): Map<String, ChatDraft> = (parsed(p[draftsKey]) as? JsonObject).orEmpty().mapNotNull { (k, v) -> one(ChatDraft.serializer(), v)?.let { k to it } }.toMap()
    private fun runsIn(p: Preferences): List<ActiveRun> = (parsed(p[runsKey]) as? JsonArray).orEmpty().mapNotNull { one(ActiveRun.serializer(), it) }
    /** [drop]: an unreadable one whose chat is going. A readable one of the same chat takes its place. */
    private fun putDrafts(p: MutablePreferences, all: Map<String, ChatDraft>, drop: (String) -> Boolean = { false }) {
        val unread = keepAside<JsonObject>(p, draftsKey).orEmpty().filter { (k, v) -> k !in all && !drop(k) && one(ChatDraft.serializer(), v) == null }
        p[draftsKey] = JsonObject(unread + all.mapValues { HermesJson.encodeToJsonElement(ChatDraft.serializer(), it.value) }).toString()
    }
    private fun putRuns(p: MutablePreferences, runs: List<ActiveRun>, drop: (JsonElement) -> Boolean = { false }) {
        val unread = keepAside<JsonArray>(p, runsKey).orEmpty().filter { one(ActiveRun.serializer(), it) == null && !drop(it) }
        p[runsKey] = JsonArray(unread + runs.map { HermesJson.encodeToJsonElement(ActiveRun.serializer(), it) }).toString()
    }
    private fun aside(key: Preferences.Key<String>) = stringPreferencesKey(key.name + "_unreadable")
    /** What is saved under [key]; if it can't be read at all, it goes aside first, as it was, beside any kept there before. */
    private inline fun <reified J : JsonElement> keepAside(p: MutablePreferences, key: Preferences.Key<String>): J? {
        val raw = p[key] ?: return null
        return parsed(raw) as? J ?: null.also { val kept = asideIn(p, key); if (raw !in kept) p[aside(key)] = JsonArray((kept + raw).map { JsonPrimitive(it) }).toString() }
    }
    /** Each list kept aside for [key], as it was. */
    private fun asideIn(p: Preferences, key: Preferences.Key<String>): List<String> {
        val raw = p[aside(key)] ?: return emptyList()
        val all = parsed(raw) as? JsonArray
        return if (all != null && all.all { it is JsonPrimitive && it.isString }) all.map { (it as JsonPrimitive).content } else listOf(raw) // one kept the way an earlier build did
    }

    // ---- 1.11.1 (#118) personal playbooks: the owner's own forms, one agent each, on this phone only ----
    private val playbooksKey = stringPreferencesKey("playbooks_v1")
    private val playbookSer = app.talaria.chat.Playbook.serializer()
    /** Oldest first. One that can't be read is left out here; every save keeps it as it was, and it goes with its agent. */
    val playbooks: Flow<List<app.talaria.chat.Playbook>> = prefs.map { p -> playbookItems(p).mapNotNull { one(playbookSer, it) } }
    suspend fun playbooksNow(): List<app.talaria.chat.Playbook> = ds.data.map { p -> playbookItems(p).mapNotNull { one(playbookSer, it) } }.first()
    /**
     * Saved in its place (an undone delete too), or after the others. Review r1: only while its agent is still on the phone, read
     * in the same write: a save (an Undo) that comes after the agent was removed saves nothing and is false.
     */
    suspend fun savePlaybook(pb: app.talaria.chat.Playbook): Boolean {
        var saved = false
        ds.edit { p ->
            if ((decode(p[agentsKey], agentList) ?: emptyList()).none { it.id == pb.agentId }) return@edit
            putPlaybooks(p) { all -> if (all.any { it.id == pb.id }) all.map { if (it.id == pb.id) pb else it } else all + pb }
            saved = true
        }
        return saved
    }
    suspend fun deletePlaybook(id: String) = ds.edit { p -> putPlaybooks(p) { all -> all.filterNot { it.id == id } } }
    private fun playbookItems(p: Preferences): List<JsonElement> = (parsed(p[playbooksKey]) as? JsonArray).orEmpty()
    /** [drop]: an unreadable one that is going (its agent's). */
    private fun putPlaybooks(p: MutablePreferences, drop: (JsonElement) -> Boolean = { false }, change: (List<app.talaria.chat.Playbook>) -> List<app.talaria.chat.Playbook>) {
        val items = keepAside<JsonArray>(p, playbooksKey).orEmpty()
        val unread = items.filter { one(playbookSer, it) == null && !drop(it) }
        val next = change(items.mapNotNull { one(playbookSer, it) })
        p[playbooksKey] = JsonArray(unread + next.map { HermesJson.encodeToJsonElement(playbookSer, it) }).toString()
    }

    /** What the parked lock-screen push kept (its subscriptions, with their secrets, and an install id): gone with it. */
    suspend fun forgetPush() { ds.edit { it.remove(pushKey); it.remove(deviceKey) } }

    /**
     * #132: which notices the owner wants. Unset or unreadable: the defaults, which are what the app did before; storage that
     * can't be read is read again a little later.
     */
    val notifyPrefs: Flow<app.talaria.notify.NotifyPrefs> = prefs.map { notifyIn(it) }
    /** At a start: storage that can't be read counts as the defaults (the app's notices as before). */
    suspend fun notifyPrefsNow(): app.talaria.notify.NotifyPrefs = try { notifyIn(ds.data.first()) } catch (_: java.io.IOException) { app.talaria.notify.NotifyPrefs() }
    private fun notifyIn(p: Preferences) = decode(p[notifyKey], app.talaria.notify.NotifyPrefs.serializer()) ?: app.talaria.notify.NotifyPrefs()
    suspend fun updateNotifyPrefs(change: (app.talaria.notify.NotifyPrefs) -> app.talaria.notify.NotifyPrefs) = ds.edit { p ->
        p[notifyKey] = HermesJson.encodeToString(app.talaria.notify.NotifyPrefs.serializer(), change(notifyIn(p)))
    }

    suspend fun updateSettings(change: (AppSettings) -> AppSettings) = ds.edit { p ->
        p[settingsKey] = HermesJson.encodeToString(AppSettings.serializer(), change(settingsIn(p[settingsKey]))) // unreadable stays locked
    }

    private fun <T> decode(raw: String?, ser: kotlinx.serialization.KSerializer<T>): T? =
        raw?.let { runCatching { HermesJson.decodeFromString(ser, it) }.getOrNull() }
}

@kotlinx.serialization.Serializable
data class AppSettings(
    val appLock: Boolean = false,
    /** #56: how long away before the app lock asks again: 0 (at once), 30, 60 or 300 seconds. */
    val lockAfterS: Int = 30,
    val askedNotifications: Boolean = false,
    /** Agents whose note about attachments has been shown. */
    val attachNoted: Set<String> = emptySet(),
    /** Settings → Colours. Whatever is wrong with it, the other settings are still read. */
    val look: app.talaria.ui.theme.Look = app.talaria.ui.theme.Look(),
    /** Settings → Replies: agents may end a reply with a card ([app.talaria.history.AnswerCards]). Off: they aren't told of it, and none is drawn. */
    val answerCards: Boolean = false,
    /** Settings → Replies: the empty message box may show what the agent suggests to type next. Off: they aren't asked for it, and none is shown. */
    val suggestNext: Boolean = false,
)

fun chatKey(agentId: String, sessionId: String) = "$agentId/$sessionId"

/** Where words a send takes wait outside the box, as they were read: taken only if they are still exactly these. More that came since (joined to them) means they were read before that. */
sealed interface Waiting {
    data class Undelivered(val chat: String, val text: String) : Waiting
    /** #108: a follow-up kept back. */
    data class Held(val chat: String, val text: String) : Waiting
}
