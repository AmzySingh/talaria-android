package app.talaria.data

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.api.SessionDto
import app.talaria.history.StepOutput
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import app.talaria.chat.ReplyDetails
import java.io.File
import java.security.MessageDigest

/** One chat not started in Talaria, as the chat list shows it: never a message of it. A phone keeps it: a field may be added, none taken away. */
@Serializable
data class SavedOther(val source: String, val id: String, val name: String? = null, val words: String? = null, val at: Double = 0.0, val ended: Double? = null, val root: String? = null) {
    fun session() = SessionDto(id, source = source, title = name, rawPreview = words, last_active = at, ended_at = ended, lineageRootId = root)
    companion object {
        /** [ended]: opened without its agent, the chat doesn't say that it is still open. */
        fun of(source: String, s: SessionDto) = SavedOther(source, s.id, s.title, s.preview, s.activityEpoch, s.ended_at, s.lineageRootId)
    }
}

/** An agent's newest ones, all that are later than [to]; null: all it has. */
@Serializable
data class SavedOthers(val rows: List<SavedOther> = emptyList(), val to: Double? = null)

/**
 * Short-term cache for instant opening (§3, §7.3): the latest 30 messages of the 20 most recent
 * chats, plus the first chat-list page per agent (and beside it the newest of its chats not started in Talaria), and the details of replies this phone saw end (#102) for as many chats.
 * Cache only: it can vanish at any time.
 * Lives in the app's cache dir, which is never backed up.
 */
class ChatCache(private val dir: File, private val write: (File, String) -> Unit = { f, words -> f.writeText(words) }) {
    init { dir.mkdirs() }

    /** Beside it first, then in its place: a write that stops half way (a full phone) leaves the earlier copy whole. */
    private fun save(f: File, words: String) {
        val tmp = File(dir, "tmp")
        try { write(tmp, words); if (!tmp.renameTo(f)) throw java.io.IOException("Couldn't save it") } finally { tmp.delete() }
    }

    @Serializable
    private data class ChatEntry(val messages: List<MessageDto>)

    private fun name(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    @Synchronized
    fun messages(agentId: String, sessionId: String): List<MessageDto>? = runCatching {
        val f = File(dir, "m_" + name(chatKey(agentId, sessionId)))
        if (!f.exists()) return null
        read(f).map(::keepable)
    }.getOrNull()

    private fun read(f: File) = HermesJson.decodeFromString(ChatEntry.serializer(), f.readText()).messages
    private fun saveRows(f: File, rows: List<MessageDto>) = save(f, HermesJson.encodeToString(ChatEntry.serializer(), ChatEntry(rows)))

    @Synchronized
    fun putMessages(agentId: String, sessionId: String, messages: List<MessageDto>) {
        runCatching {
            if (chatKey(agentId, sessionId) in deleted || agentId in removedAgents) return
            val f = File(dir, "m_" + name(chatKey(agentId, sessionId)))
            val tools = app.talaria.history.Transcript.toolNames(messages)
            saveRows(f, messages.takeLast(MAX_MESSAGES).map { shortened(keepable(it), tools) })
            prune()
        }
    }

    /** What the phone never keeps goes: a picture's bytes (#159) and what is in a text file the owner sent, also when they are parts of one message. */
    private fun keepable(m: MessageDto): MessageDto {
        fun words(e: JsonElement): JsonElement = if (e is JsonPrimitive && e.isString) app.talaria.attach.Parts.withoutContents(e.content).let { if (it == e.content) e else JsonPrimitive(it) } else e
        fun part(p: JsonElement): JsonElement = if (p is JsonObject) p["text"]?.let { JsonObject(p + ("text" to words(it))) } ?: p else words(p)
        val bare = m.withoutPictureData()
        val c = bare.content
        return if (m.role != "user" || c == null) bare else bare.copy(content = if (c is JsonArray) JsonArray(c.map(::part)) else part(c))
    }

    /**
     * #159: once after the update, off the main thread: what isn't kept any more is taken out of the copies an older version saved,
     * without the chats being opened. A copy that can't be read, or a write that a kill cut short, goes.
     */
    fun cleanOldCopies() {
        val done = File(dir, "cleaned")
        if (done.exists()) return
        val old = dir.listFiles { f -> f.isFile && (f.name.startsWith("m_") || f.name == "tmp") } ?: return
        // Each is read and written back in one go behind the lock: a copy the app saves meanwhile comes before or after, and stays.
        // One at a time: a chat being opened never waits for all of them.
        val left = old.count { f -> synchronized(this) { f.exists() && !cleaned(f) } }
        if (left == 0) runCatching { done.createNewFile() } // otherwise again at the next start
    }
    /** False: it couldn't be done (a full phone); the copy is as it was. */
    private fun cleaned(f: File): Boolean {
        val rows = (if (f.name == "tmp" || f.length() > OLD_COPY) null else runCatching { read(f) }.getOrNull()) ?: return f.delete()
        val kept = rows.map(::keepable)
        if (kept == rows) return true
        val at = f.lastModified() // [prune] goes by it
        return runCatching { saveRows(f, kept); f.setLastModified(at) }.isSuccess
    }

    /** Step results can be 100,000 characters: the phone keeps the start, the rest comes from the agent. */
    private fun shortened(m: MessageDto, tools: Map<String?, String>): MessageDto {
        if (m.role != "tool" || m.talaria_cut != null || m.text.length <= StepOutput.MAX_CACHED) return m
        val full = StepOutput.readable(m.text.trim())
        return m.copy(content = JsonPrimitive(StepOutput.clip(full, StepOutput.MAX_CACHED)), talaria_cut = full.length, talaria_failed = m.step.failed, talaria_exit = m.step.exit, talaria_why = m.step.why.takeIf { it.isNotEmpty() },
            talaria_pages = m.pages(tools[m.tool_call_id]).map { app.talaria.api.CachedPage(it.address.url, it.title) }.takeIf { it.isNotEmpty() })
    }

    /** #102: the details of this chat's replies this phone saw end, by message. */
    @Synchronized
    fun details(agentId: String, sessionId: String): Map<String, ReplyDetails> = runCatching {
        val f = File(dir, "d_" + name(chatKey(agentId, sessionId)))
        if (!f.exists()) return emptyMap()
        HermesJson.decodeFromString(detailMap, f.readText())
    }.getOrNull() ?: emptyMap()

    @Synchronized
    fun putDetails(agentId: String, sessionId: String, messageKey: String, details: ReplyDetails) {
        runCatching {
            if (chatKey(agentId, sessionId) in deleted || agentId in removedAgents) return
            save(File(dir, "d_" + name(chatKey(agentId, sessionId))), HermesJson.encodeToString(detailMap, details(agentId, sessionId) + (messageKey to details)))
            prune("d_")
        }
    }
    private val detailMap by lazy { MapSerializer(String.serializer(), ReplyDetails.serializer()) }

    private val deleted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val removedAgents: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The chat was deleted, or its agent removed, since the app started. Not behind the lock: a notice asks, and can't wait on the disk. */
    fun gone(agentId: String, sessionId: String): Boolean = chatKey(agentId, sessionId) in deleted || agentId in removedAgents

    /** A removed agent: the files don't say whose they are, so the whole cache goes (it fills again from the agents). */
    @Synchronized
    fun forgetAgent(agentId: String) { removedAgents += agentId; clear() }

    /** A deleted chat: its messages and its line in the saved list, also in a list that was asked for before. */
    @Synchronized
    fun forgetChat(agentId: String, sessionId: String) {
        markDeleted(agentId, sessionId)
        lists.computeIfPresent(agentId) { _, l -> l.filter { it.id != sessionId } } // also when the saved list's file is gone
        dropMessages(agentId, sessionId)
        File(dir, "d_" + name(chatKey(agentId, sessionId))).delete()
        sessions(agentId)?.let { putSessions(agentId, it) }
    }

    /** At once, before [forgetChat] waits its turn for the disk: [gone] says so from now on. */
    fun markDeleted(agentId: String, sessionId: String) { deleted += chatKey(agentId, sessionId) }

    @Synchronized
    fun dropMessages(agentId: String, sessionId: String) {
        File(dir, "m_" + name(chatKey(agentId, sessionId))).delete()
    }

    @Synchronized
    fun sessions(agentId: String): List<SessionDto>? = runCatching {
        val f = File(dir, "s_" + name(agentId))
        if (!f.exists()) return null
        HermesJson.decodeFromString(ListSerializer(SessionDto.serializer()), f.readText()).also { lists[agentId] = it }
    }.getOrNull()

    /** Each agent's list as last read or written here: for a notice's chat title, which can't wait while the disk is busy. */
    private val lists = java.util.concurrent.ConcurrentHashMap<String, List<SessionDto>>()
    fun knownSessions(agentId: String): List<SessionDto>? = lists[agentId]

    @Synchronized
    fun putSessions(agentId: String, sessions: List<SessionDto>) {
        runCatching {
            if (agentId in removedAgents) return
            val kept = sessions.map { it.copy(rawPreview = it.preview) }.filter { chatKey(agentId, it.id) !in deleted }
            lists[agentId] = kept
            save(File(dir, "s_" + name(agentId)), HermesJson.encodeToString(ListSerializer(SessionDto.serializer()), kept))
        }
    }

    /** What an earlier version, or a write that was cut short, left unreadable counts as nothing saved. */
    @Synchronized
    fun others(agentId: String): SavedOthers? = runCatching {
        HermesJson.decodeFromString(SavedOthers.serializer(), File(dir, "o_" + name(agentId)).takeIf { it.exists() }?.readText() ?: return null)
    }.getOrNull()

    @Synchronized
    fun putOthers(agentId: String, others: SavedOthers) {
        runCatching { if (agentId !in removedAgents) save(File(dir, "o_" + name(agentId)), HermesJson.encodeToString(SavedOthers.serializer(), others)) }
    }

    @Synchronized
    fun clear() { lists.clear(); dir.listFiles()?.forEach { it.delete() } }

    /** The newest [MAX_CHATS] chats' files of one kind are kept. */
    private fun prune(kind: String = "m_") {
        val files = dir.listFiles { f -> f.name.startsWith(kind) }?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_CHATS).forEach { it.delete() }
    }

    companion object {
        const val MAX_MESSAGES = 30
        const val MAX_CHATS = 20
        /** No copy without pictures comes near this many bytes: an older one that does isn't even read. */
        private const val OLD_COPY = 8_000_000L
    }
}
