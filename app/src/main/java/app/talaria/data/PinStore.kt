package app.talaria.data

import app.talaria.api.HermesJson
import app.talaria.history.ReplyQuote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import java.util.UUID

/** An explicit local copy, with its source chat and turn recorded. Never treated as the current source. */
@Serializable
data class BoardPin(
    val id: String = UUID.randomUUID().toString(),
    val board: String,
    val sessionId: String,
    val turn: String,
    val text: String,
    val savedAtMs: Long,
    val days: Int? = null,
    /** 0.0.10 (KEEP-8): when the owner last said "Still right". Null: never, or saved by an older version. The days count from here then. */
    val checkedAtMs: Long? = null,
) {
    /** When it is time for another look; null: no reminder. A check from the future (the clock was wrong, and was set back since) isn't believed: it would keep quiet until then. */
    fun dueAt(now: Long): Long? = days?.let { (checkedAtMs?.takeIf { at -> at <= now + DAY_MS } ?: savedAtMs) + it * DAY_MS }
    fun due(now: Long) = dueAt(now)?.let { now >= it } ?: false
    /** #185: as it reads. Pins are copies of the agent's answers: one saved before markers were taken out may still hold them. Stored as it is. */
    fun shown(): BoardPin = app.talaria.history.ReplyMarkers.clean(text).let { if (it === text) this else copy(text = it) }
    /** Review r1: what two copies of one reply share: under a live reply it is as streamed, from the history trimmed, and an old copy may hold markers. */
    internal fun words(): String = shown().text.trim()
    fun followUp() = ReplyQuote.withQuote("Please check whether this saved information is still current, and explain any changes.", text)
    companion object { const val DAY_MS = 86_400_000L }
}

/** [bytes] in [dest] all at once, or [dest] as it was. What the system says (its own words, a path) is only the cause: this is shown. */
internal fun putWhole(tmp: File, dest: File, bytes: ByteArray) {
    try {
        java.io.FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(dest)) throw IOException("not renamed")
    } catch (e: IOException) { throw IOException("Couldn't save that change. Is the phone full?", e) }
}

/** One agent's saved answers as read: [pins], and whether some couldn't be ([damaged]; they are kept on the phone as they were). */
class Shelf(val pins: List<BoardPin>, val damaged: Boolean = false)

/** Same SecretCipher as AppStore and attachments; files live in noBackupFilesDir. No network or background checks. */
class PinStore(private val dir: File, private val cipher: SecretCipher, private val store: AppStore, scope: CoroutineScope) {
    private val gate = Mutex()
    private val changed = MutableStateFlow(0L)
    private fun name(agent: String) = java.security.MessageDigest.getInstance("SHA-256").digest(agent.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun file(agent: String) = File(dir, name(agent))

    init {
        // Watch only the set of saved agent ids, not unrelated store writes. Also sweeps after a crash between removal and cleanup.
        scope.launch(Dispatchers.IO) {
            store.agents.map { list -> list.map { it.id }.toSet() }.distinctUntilChanged().collectLatest {
                AppStore.untilRead { prune() }
            }
        }
    }

    fun watch(agent: String) = watchShelf(agent).map { it.pins }
    fun watchShelf(agent: String) = changed.map { shelf(agent) }
    /** 1.12.0 (#195): several agents' at once, each read on its own: one that can't be read never hides the others. */
    fun watchAll(agents: List<String>) = changed.map { agents.associateWith { a -> try { shelf(a) } catch (_: IOException) { Shelf(emptyList(), damaged = true) } } }
    suspend fun cards(agent: String): List<BoardPin> = shelf(agent).pins
    private suspend fun shelf(agent: String): Shelf = withContext(Dispatchers.IO) {
        gate.withLock { if (store.agentsNow().none { it.id == agent }) Shelf(emptyList()) else read(agent).let { Shelf(it.pins, it.unread.isNotEmpty()) } }
    }

    /**
     * 1.12.1 (KEEP-9): a [BoardPin.board] may be empty: in no group. [once]: the same words from the same chat are saved only once,
     * however often the owner taps (a finished answer's turn gets another name in the history, so that isn't compared). Returns the copy that is there now.
     */
    suspend fun save(agent: String, pin: BoardPin, once: Boolean = false): BoardPin {
        var there: BoardPin? = null
        val words = pin.words()
        edit(agent) { old ->
            there = old.firstOrNull { it.id == pin.id || once && it.sessionId == pin.sessionId && it.words() == words }
            if (there != null) old else added(old, pin)
        }
        return there ?: pin
    }
    private fun added(old: List<BoardPin>, pin: BoardPin): List<BoardPin> {
        detailsFit(pin.board, pin.days)
        require(pin.text.isNotBlank() && pin.text.length <= 20_000) { "Choose up to 20,000 characters to save." }
        require(pin.sessionId.isNotBlank() && pin.turn.isNotBlank()) { "This answer has no saved source yet." }
        require(old.size < 100) { "This agent has 100 saved answers. Remove one before saving another." }
        require(old.sumOf { it.text.length } + pin.text.length <= 500_000) { "This agent's saved answers are full. Remove one before saving another." }
        return old + pin.copy(board = pin.board.trim())
    }
    private fun detailsFit(board: String, days: Int?) {
        require(board.trim().length <= 80) { "Use a group name of up to 80 characters." }
        require(days == null || days in 1..3650) { "Use a whole number from 1 to 3650, or leave it empty." }
    }
    /** 1.12.1 (KEEP-9): the group and the reminder, given after it was saved. The copy, where it is from and when it was saved stay. */
    suspend fun details(agent: String, id: String, board: String, days: Int?) = edit(agent) { all ->
        detailsFit(board, days)
        require(all.any { it.id == id }) { "This saved answer has been removed." }
        all.map { if (it.id == id) it.copy(board = board.trim(), days = days) else it }
    }
    /** What [stillRight] did to one: as it [was], as it is [now]. */
    class Checked(val was: BoardPin, val now: BoardPin)
    /**
     * 0.0.10 (KEEP-8): the owner says that it is still right: its days count from [now]. [seen]: what they looked at. Null: that isn't there any more,
     * or was checked meanwhile (a second tap): nothing is written.
     */
    suspend fun stillRight(agent: String, seen: BoardPin, now: Long = System.currentTimeMillis()): Checked? {
        var done: Checked? = null
        edit(agent) { all ->
            val was = all.firstOrNull { it.id == seen.id && it.days != null && it.checkedAtMs == seen.checkedAtMs } ?: return@edit all
            val after = was.copy(checkedAtMs = now); done = Checked(was, after)
            all.map { if (it === was) after else it }
        }
        return done
    }
    /** Exactly what it was, if nothing has changed it since. False: something has, or it was removed, and it stays as it is. */
    suspend fun undo(agent: String, c: Checked): Boolean {
        var done = false
        edit(agent) { all -> done = c.now in all; if (done) all.map { if (it == c.now) c.was else it } else all }
        return done
    }
    suspend fun remove(agent: String, id: String) = edit(agent) { all -> all.filterNot { it.id == id } }
    suspend fun moveUp(agent: String, id: String) = edit(agent) { all ->
        val i = all.indexOfFirst { it.id == id }
        val j = if (i < 0) -1 else (0 until i).lastOrNull { all[it].board == all[i].board } ?: -1
        all.toMutableList().also { if (j >= 0) { val item = it[i]; it[i] = it[j]; it[j] = item } }
    }

    /** [unread]: single copies this version can't read. They hide nothing else, and every write keeps them as they were (#195). */
    private class Held(val pins: List<BoardPin>, val unread: List<JsonElement> = emptyList())

    private fun read(agent: String): Held {
        val f = file(agent)
        if (!f.exists()) return Held(emptyList())
        return try {
            if (f.length() > MAX_FILE_BYTES) throw IOException("too large")
            val plain = cipher.decrypt(f.readText()) ?: throw IOException("couldn't be unlocked")
            val all = HermesJson.parseToJsonElement(plain) as? JsonArray ?: throw IOException("not a list")
            val each = all.map { e -> e to try { HermesJson.decodeFromJsonElement(BoardPin.serializer(), e) } catch (_: IllegalArgumentException) { null } }
            Held(each.mapNotNull { it.second }, each.filter { it.second == null }.map { it.first })
        } catch (e: Exception) { throw IOException("Couldn't read these saved answers. They have been kept.", e) }
    }

    private suspend fun edit(agent: String, change: (List<BoardPin>) -> List<BoardPin>) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (store.agentsNow().none { it.id == agent }) throw IOException("This agent was removed.")
            val held = read(agent)
            val now = change(held.pins)
            if (now === held.pins) return@withLock // saved already: nothing to write, so nothing that can fail
            val next = held.unread + now.map { HermesJson.encodeToJsonElement(BoardPin.serializer(), it) }
            dir.mkdirs()
            val dest = file(agent); val tmp = File(dir, dest.name + ".tmp")
            try {
                val bytes = try { cipher.encrypt(JsonArray(next).toString()).toByteArray() } catch (e: Exception) { throw IOException("Couldn't save that change.", e) }
                if (bytes.size.toLong() > MAX_FILE_BYTES) throw IOException("This agent's saved answers are full. Remove one before saving another.")
                putWhole(tmp, dest, bytes)
                changed.value++
            } finally { tmp.delete() }
        }
    }

    /** Only the latest saved list is used: an unreadable list never deletes boards, and an old emission never deletes a newly added agent's board. */
    suspend fun prune() = withContext(Dispatchers.IO) {
        gate.withLock {
            val ids = store.agentIdsOrNull() ?: return@withLock
            val keep = ids.map(::name).toSet()
            var deleted = false
            dir.listFiles()?.filter { it.name.removeSuffix(".tmp") !in keep }?.forEach {
                val removed = it.delete()
                if (!removed && it.exists()) throw IOException("Couldn't remove these saved answers.")
                if (removed) deleted = true
            }
            if (deleted) changed.value++
        }
    }

    companion object { private const val MAX_FILE_BYTES = 4_000_000L }
}
