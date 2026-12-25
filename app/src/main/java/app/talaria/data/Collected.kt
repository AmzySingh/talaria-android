package app.talaria.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.HermesJson
import app.talaria.attach.AttachStore
import app.talaria.attach.Attached
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/** 1.11.1 (#118): one thing kept for later in the Pocket inbox: a note, a photo, or text (a link) shared from another app. */
@Serializable
data class Captured(
    val id: String = UUID.randomUUID().toString(),
    val kind: Kind,
    /** A note's or a link's words; empty for a photo. */
    val text: String = "",
    /** A photo's bytes are in the inbox's own encrypted files, under this. */
    val photo: Attached? = null,
    val atMs: Long,
) {
    @Serializable enum class Kind { Note, Photo, Link }
    /** 1.12.1 (KEEP-7): "Keep it" was tapped: it stays until it is removed. */
    val kept: Boolean get() = atMs >= Collected.KEPT_AT
    /** How many days from today it goes: 0 is today, 1 tomorrow. By the calendar, as the words on screen are. */
    fun daysLeft(now: Long, zone: ZoneId = ZoneId.systemDefault()): Int =
        ChronoUnit.DAYS.between(day(now, zone), day(atMs + Collected.KEEP_MS, zone)).toInt().coerceIn(0, 7)
}

private fun day(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

/**
 * 1.11.1 (#118): the Pocket inbox (the Notes of Saved, #195). Notes, photos and shared links, kept on the phone with no agent chosen yet:
 * encrypted with the app's SecretCipher (as the pinboards and attachments are), in noBackupFilesDir, each for [KEEP_MS] and
 * then deleted unless the owner keeps it ([keep]), at most [MAX_ITEMS] (and [MAX_PHOTOS] photos, what one message can carry). Nothing here is ever sent: the
 * owner picks some, they land in a chat's box, and the owner sends from there.
 */
class Collected(private val dir: File, private val cipher: SecretCipher, scope: CoroutineScope, now: () -> Long = System::currentTimeMillis) {
    /** The time things run out by; the screen counts with it too. A test can move it. */
    @Volatile internal var now: () -> Long = now
    /** What is typed for a note and not saved yet: still there when the screen is opened again, for as long as the app runs. */
    var jot by mutableStateOf("")
    private val gate = Mutex()
    private val photos = AttachStore(File(dir, "photos"), cipher)
    private val list = File(dir, "list")
    private val shown = MutableStateFlow<List<Captured>?>(null)
    /** What is kept, oldest first; null until first read. */
    val items: StateFlow<List<Captured>?> = shown.asStateFlow()
    private val odd = MutableStateFlow(false)
    /** Some of what is kept couldn't be read (1.12.0): it stays as it is, and the rest shows. */
    val damaged: StateFlow<Boolean> = odd.asStateFlow()

    // What has run out goes at the start too, not only when the screen is opened.
    init { scope.launch(Dispatchers.IO) { try { load() } catch (_: IOException) { } } }

    /** Reads it again, dropping what has run out. */
    suspend fun load(): List<Captured> = edit { it }

    suspend fun addNote(text: String) = add(Captured(kind = Captured.Kind.Note, text = words(text), atMs = now()))
    /** Text another app shared (already made safe by [app.talaria.Share.clean]). */
    suspend fun addLink(text: String) = add(Captured(kind = Captured.Kind.Link, text = words(text), atMs = now()))

    /** A photo, already made small and stripped of what the camera put in it ([app.talaria.attach.Reader.picture]). */
    suspend fun addPhoto(jpeg: ByteArray) = addPhotos(listOf(jpeg))

    /** 0.0.2 (OUT-13): the same for several, all of them or none: what was written of them goes again when one can't be kept ([tidy]). */
    suspend fun addPhotos(jpegs: List<ByteArray>) = edit { old ->
        require(jpegs.isNotEmpty() && jpegs.all { it.isNotEmpty() }) { "That photo is empty." }
        roomFor(old, jpegs.size)
        val there = old.count { it.kind == Captured.Kind.Photo }
        require(there + jpegs.size <= MAX_PHOTOS) { if (jpegs.size == 1) "Saved holds $MAX_PHOTOS photos at most. Remove one first." else "Saved holds $MAX_PHOTOS photos at most and has $there. Remove some first, or share fewer." }
        old + jpegs.map { jpeg ->
            val a = try { photos.put("photo.jpg", Attached.Kind.Picture, jpeg) } catch (e: Exception) { throw IOException("Couldn't keep ${if (jpegs.size == 1) "that photo" else "those photos"}. Is the phone full?", e) }
            Captured(kind = Captured.Kind.Photo, photo = a, atMs = now())
        }
    }

    /** 1.12.1 (KEEP-7): these stay until they are removed; also one whose week ended just as the owner tapped, while it is still here. */
    suspend fun keep(ids: Set<String>) = edit(ids) { all -> require(all.any { it.id in ids }) { "That has gone already." }; all }

    suspend fun remove(ids: Set<String>) = edit { all -> all.filterNot { it.id in ids } }

    /**
     * A kept photo's bytes, or null if it has gone (run out, removed). Read again first (review r1): also before the inbox was
     * first read (a share restored as the app starts), and never one that has run out meanwhile.
     */
    suspend fun photoBytes(id: String): ByteArray? = withContext(Dispatchers.IO) {
        gate.withLock {
            val t = now()
            val all = shown.value?.takeIf { l -> l.all { t < it.atMs + KEEP_MS } } ?: tidy { it }
            all.firstOrNull { it.id == id }?.photo?.let { photos.get(it) }
        }
    }

    private fun words(text: String): String = text.trim().also {
        require(it.isNotEmpty()) { "Write something first." }
        require(it.length <= MAX_TEXT) { "Keep it under ${"%,d".format(MAX_TEXT)} characters." }
    }
    private fun roomFor(old: List<Captured>, more: Int = 1) = require(old.size + more <= MAX_ITEMS) { "Saved holds $MAX_ITEMS notes, photos and links at most. Remove some first." }
    private suspend fun add(c: Captured) = edit { old -> roomFor(old); old + c }

    /** [unread]: single things this version can't read. They hide nothing else, and every write keeps them as they were (#195). */
    private class Held(val items: List<Captured>, val unread: List<JsonElement> = emptyList()) {
        /** Every photo still named: anything an unread one says anywhere may be its photo's name. */
        fun photos(of: List<Captured> = items): Set<String> = buildSet { of.forEach { c -> c.photo?.let { add(it.id) } }; unread.forEach { words(it) } }
        private fun MutableSet<String>.words(e: JsonElement) { when (e) { is JsonPrimitive -> add(e.content); is JsonArray -> e.forEach { words(it) }; is JsonObject -> e.values.forEach { words(it) } } }
    }

    private fun read(): Held {
        if (!list.exists()) return Held(emptyList())
        return try {
            if (list.length() > MAX_FILE_BYTES) throw IOException("too large")
            val all = HermesJson.parseToJsonElement(cipher.decrypt(list.readText()) ?: throw IOException("couldn't be unlocked")) as? JsonArray ?: throw IOException("not a list")
            val each = all.map { e -> e to try { HermesJson.decodeFromJsonElement(Captured.serializer(), e) } catch (_: IllegalArgumentException) { null } }
            Held(each.mapNotNull { it.second }, each.filter { it.second == null }.map { it.first })
        } catch (e: Exception) { throw IOException("Couldn't read your notes. They have been kept.", e) }
    }

    /** Read, without what has run out, changed, written (only if it changed), and what no item refers to deleted. */
    private suspend fun edit(keep: Set<String> = emptySet(), change: (List<Captured>) -> List<Captured>): List<Captured> = withContext(Dispatchers.IO) { gate.withLock { tidy(keep, change) } }

    /** [edit]'s work, with [gate] held. */
    private fun tidy(keep: Set<String> = emptySet(), change: (List<Captured>) -> List<Captured>): List<Captured> {
        val held = read(); val old = held.items
        val t = now()
        val fresh = old.map { if (it.id in keep) it.copy(atMs = KEPT_AT) else it }.filter { t < it.atMs + KEEP_MS }
        val next = try { change(fresh).also { if (it != old) write(held.unread, it) } }
            // Not kept: a photo already put for it goes again (what the list still names stays).
            catch (e: Exception) { photos.sweep(held.photos(), Long.MAX_VALUE); throw e }
        // The photos of what has gone, and any left over from a write that didn't finish. All of them, whatever their
        // files' times say (review r1: a clock set back): nothing else writes here, and the gate is held.
        photos.sweep(held.photos(of = next), Long.MAX_VALUE)
        shown.value = next; odd.value = held.unread.isNotEmpty()
        return next
    }

    private fun write(unread: List<JsonElement>, next: List<Captured>) {
        dir.mkdirs()
        val tmp = File(dir, "list.tmp")
        val read = next.map { HermesJson.encodeToJsonElement(Captured.serializer(), it) }
        fun sealed(all: List<JsonElement>) = try { cipher.encrypt(JsonArray(all).toString()).toByteArray() } catch (e: Exception) { throw IOException("Couldn't save that change.", e) }
        try {
            val bytes = sealed(unread + read)
            // Review r1: never a list too big to be read again (it would lock the whole inbox); the last one stays.
            if (bytes.size > MAX_FILE_BYTES) throw IllegalArgumentException(when {
                // 1.12.1: the owner's own would fit: it is what they can't see here that takes the room, and they are told so.
                unread.isEmpty() || sealed(read).size > MAX_FILE_BYTES -> "Your notes are full. Remove something first."
                next.size > 1 -> "Notes this version can't read are taking up the room. Remove something else, or update Talaria."
                else -> "Notes this version can't read are taking up the room. Updating Talaria may help."
            })
            putWhole(tmp, list, bytes)
        } finally { tmp.delete() }
    }

    companion object {
        /** How long something is kept: a week. */
        const val KEEP_MS = 7 * 86_400_000L
        /**
         * 1.12.1: what [keep] sets [Captured.atMs] to: the year 10000. No mark of its own, on purpose: an older version, which knows
         * only the week, would drop a mark it doesn't know and delete the note. By this time it keeps it too (as "2912000 days left").
         */
        const val KEPT_AT = 253_402_300_800_000L
        const val MAX_ITEMS = 50
        const val MAX_PHOTOS = app.talaria.attach.Limits.PICTURES
        const val MAX_TEXT = app.talaria.Share.MAX
        private const val MAX_FILE_BYTES = 4_000_000L

        /**
         * Review r1: how long until what [items] shows next changes, at [now]: one of them runs out, or the day ends
         * and its days left go down by one. Null: nothing to wait for (what is kept until removed changes nothing). Never less than a second, so a list that can't be read isn't tried at once again.
         */
        fun nextChange(items: List<Captured>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? = items.filterNot { it.kept }.minOfOrNull { it.atMs + KEEP_MS - now }
            ?.coerceAtMost(day(now, zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - now)?.coerceAtLeast(1_000L)

        /** The notes and links picked, oldest first, for one message: photos go as attachments. */
        fun words(picked: List<Captured>): String = picked.filter { it.kind != Captured.Kind.Photo }.joinToString("\n\n") { it.text }
    }
}
