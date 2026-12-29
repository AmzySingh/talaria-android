package app.talaria.attach

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.HermesJson
import app.talaria.data.SecretCipher
import app.talaria.data.chatKey
import app.talaria.data.putWhole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** A picture by what it is, the sha256 of the bytes that were sent, and its size. [from]: where its bytes are until the agent has the message. */
data class Pic(val hash: String, val w: Int, val h: Int, val from: Attached? = null)

/** What a message says of what went with it: the [pictures] to show, and the words for the rest ("" if there is no rest). */
data class WithMessage(val pictures: List<Pic>, val with: String)

/**
 * 0.0.9: the pictures sent from this phone, so a chat can go on showing them: Hermes gives none back. The very file [AttachStore] had is
 * kept (moved, never written twice) once the agent has the message: encrypted, never backed up. A message's row names each of its
 * pictures by the hash of its bytes; nothing else says which picture was whose, and without it none is shown.
 *
 * [LIMIT] bytes at most, a message's pictures together, those sent longest ago first; their hashes stay, so that the chat can say they are
 * gone. A picture goes with the last chat it was sent in. All of this is an extra: nothing here can stop or delay a message.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SentPictures(
    private val dir: File, private val attached: AttachStore, private val cipher: SecretCipher, private val scope: CoroutineScope,
    private val limit: Long = LIMIT, private val maxGone: Int = MAX_GONE,
    /** The chat was deleted, or its agent removed. */
    private val gone: (agentId: String, sessionId: String) -> Boolean = { _, _ -> false },
) {
    /** [file]: its name here; null: it had to make room. [size]: of the picture itself, [disk]: of its file. [sent]: counts up, the same for all of one message. */
    @Serializable
    internal data class Kept(val hash: String, val w: Int, val h: Int, val file: String? = null, val size: Int = 0, val disk: Long = 0, val chats: List<String> = emptyList(), val sent: Long = 0)
    @Serializable
    private data class Index(val pictures: List<Kept> = emptyList())

    /** Off the main thread, one at a time and in order: also while one of them waits to read the list again. */
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val turn = Mutex()
    private val drawing = Dispatchers.IO.limitedParallelism(2)
    private val kept = AttachStore(dir, cipher)
    private val list = File(dir, INDEX)
    private val read = CompletableDeferred<Unit>()

    internal var known by mutableStateOf<Map<String, Kept>>(emptyMap())
        private set
    /** By a file's name: it isn't there, or isn't that picture. One that only can't be read just now isn't in here. */
    private val broken = mutableStateMapOf<String, Boolean>()
    /** By an attachment's id: what was found in the bytes that went out, where that isn't what [AttachStore.put] noted (attached by an older version). */
    private val went = mutableStateMapOf<String, Pic>()

    /** Reads the list, off the main thread. A chat waits for it ([ready]), so that it has room for its pictures from the start. */
    fun open(): Job = scope.launch(io) { try { turn.withLock { listed() } } finally { read.complete(Unit) } }
    internal var readyMs = READY_MS
    suspend fun ready() { if (!read.isCompleted) withTimeoutOrNull(readyMs) { read.await() } }

    // ---------------------------------------------------------------- what a message shows

    /** Of a message in the history: [count] pictures, of which [hashes] are named. */
    fun of(count: Int, hashes: List<String>, files: List<String>): WithMessage = shown(count, hashes.map { h -> known[h]?.let { Pic(h, it.w, it.h) } }, files)

    /** The same of a message this phone is sending or has just sent, from what was attached to it. */
    fun of(items: List<Attached>): WithMessage {
        val pictures = items.filter { it.kind == Attached.Kind.Picture }
        return shown(pictures.size, pictures.map { a -> picOf(a)?.copy(from = a) }, items.filter { it.kind == Attached.Kind.Text }.map { it.name })
    }

    private fun shown(count: Int, pictures: List<Pic?>, files: List<String>): WithMessage {
        val here = pictures.filterNotNull().filter(::isHere)
        val rest = maxOf(count, pictures.size) - here.size
        // One of them known: they were sent from this phone, and the others aren't on it any more. None: nobody knows, and it says only that they were there.
        val said = if (rest > 0 && pictures.any { it != null }) listOf("${Parts.line(rest, emptyList())}, not on this phone any more") + files else null
        return WithMessage(here, said?.joinToString(" · ") ?: Parts.line(rest, files))
    }

    /** Until it turns out not to be: one that can't be read just now keeps its room, and is read again when it is next shown. */
    fun isHere(p: Pic): Boolean = files(p).any { broken[it] != true }
    /** Where it can be: kept, or still (or again) with the message it is sent in. */
    private fun files(p: Pic): List<String> = listOfNotNull(known[p.hash]?.file, p.from?.id).distinct()

    private fun picOf(a: Attached): Pic? = went[a.id] ?: if (a.hash != null && a.w > 0 && a.h > 0) Pic(a.hash, a.w, a.h) else null

    // ---------------------------------------------------------------- the pictures themselves

    /** Newest used, small: at most [PREVIEWS] bytes of them. */
    private val previews = object : android.util.LruCache<String, Bitmap>(PREVIEWS) { override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount }
    private fun name(p: Pic, w: Int, h: Int) = "${p.hash} $w $h"
    fun preview(p: Pic, w: Int, h: Int): Bitmap? = previews.get(name(p, w, h))

    /** It drawn to fill [w] x [h], no larger than that needs. Null: it can't be read now, or isn't here ([isHere]). */
    suspend fun makePreview(p: Pic, w: Int, h: Int): Bitmap? = preview(p, w, h) ?: draw(p) { b, width, height ->
        val scale = maxOf(w.toFloat() / width, h.toFloat() / height).coerceAtMost(1f)
        val tw = maxOf(1, (width * scale).toInt()); val th = maxOf(1, (height * scale).toInt())
        val o = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(maxOf(1, (1 / scale).toInt())) }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)?.let { big ->
            if (big.width <= tw || big.height <= th) big else Bitmap.createScaledBitmap(big, tw, th, true).also { if (it !== big) big.recycle() }
        }
    }?.also { previews.put(name(p, w, h), it) }

    /** All of it, for the full screen. Whoever asks holds it, nobody else. */
    suspend fun whole(p: Pic): Bitmap? = draw(p) { b, _, _ -> BitmapFactory.decodeByteArray(b, 0, b.size) }

    private suspend fun draw(p: Pic, make: (ByteArray, Int, Int) -> Bitmap?): Bitmap? = withContext(drawing) {
        fun once(): Bitmap? = try { bytes(p)?.let { b -> sizeOf(b)?.let { (w, h) -> make(b, w, h) } } } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
        // Asked once more: its file may just have been on its way, or the phone's key store busy.
        once() ?: if (isHere(p)) { delay(AGAIN_MS); once() } else null
    }

    /** Only ever the picture of that very hash. */
    internal fun bytes(p: Pic): ByteArray? = files(p).filter { broken[it] != true }.firstNotNullOfOrNull { f ->
        try {
            // In this order: it is moved from the first to the second.
            val at = listOf(attached, kept).firstOrNull { it.has(f) }
            val b = at?.let { it.read(f) ?: if (works()) it.read(f) else return@firstNotNullOfOrNull null }
            b?.takeIf { sha256(it) == p.hash } ?: null.also { broken[f] = true }
        } catch (_: IOException) { null }
    }

    /** What can't be decrypted is damaged only if the phone's key store does its work otherwise. */
    private fun works(): Boolean = try { "x".repeat(400_000).let { cipher.decrypt(cipher.encrypt(it)) == it } } catch (_: Exception) { false } catch (_: OutOfMemoryError) { false }

    // ---------------------------------------------------------------- what is kept

    /** The bytes that are about to go out: what they are is taken from themselves. */
    fun going(items: List<Pair<Attached, ByteArray>>) {
        for ((a, b) in items) if (a.kind == Attached.Kind.Picture) runCatching {
            val hash = sha256(b)
            if (picOf(a)?.hash != hash) sizeOf(b)?.let { (w, h) -> went[a.id] = Pic(hash, w, h) }
        }
    }

    /** The agent has the message (or had: said again when its task is over). Its pictures stay on the phone, its other files go. */
    fun sent(agentId: String, sessionId: String?, files: List<Attached>): Job? {
        val (pictures, others) = files.partition { it.kind == Attached.Kind.Picture }
        attached.drop(others)
        return if (pictures.isEmpty()) null else scope.launch(io) { turn.withLock { try { keep(agentId, sessionId, pictures) } catch (_: Exception) { drop(pictures) } } }
    }
    private fun drop(pictures: List<Attached>) { attached.drop(pictures); pictures.forEach { a -> if (known.values.none { it.file == a.id }) broken[a.id] = true } }

    private suspend fun keep(agentId: String, sessionId: String?, pictures: List<Attached>) {
        if (sessionId == null || gone(agentId, sessionId) || !listed(anew = true)) return drop(pictures)
        val chat = chatKey(agentId, sessionId); val all = LinkedHashMap(known); val now = (all.values.maxOfOrNull { it.sent } ?: 0) + 1
        for (a in pictures) {
            val p = picOf(a)
            if (p == null) { drop(listOf(a)); continue }
            val old = all[p.hash]; val new = attached.has(a)
            val here = old?.file?.takeIf { broken[it] != true && File(dir, it).isFile }
            if (!new && here != null && chat in old.chats) continue // said again
            // The same picture sent before: its one copy stays.
            val file = if (here != null) here.also { drop(listOf(a)) } else if (attached.move(a, dir) || kept.has(a)) a.id.also(broken::remove) else null
            if (file == null) { drop(listOf(a)); continue }
            all[p.hash] = Kept(p.hash, p.w, p.h, file, if (here != null) old.size else a.bytes, onDisk(File(dir, file)), (old?.chats.orEmpty() + chat).distinct(), now)
        }
        if (all != known) save(trimmed(all))
    }

    /** Those of [chat]'s messages: a copy of a chat (a branch) has them as well, and they stay until the last such chat goes. */
    fun seen(agentId: String, sessionId: String, hashes: Collection<String>) {
        val chat = chatKey(agentId, sessionId)
        if (hashes.any { h -> known[h]?.let { chat !in it.chats } == true }) change { all -> if (gone(agentId, sessionId)) all else all.mapValues { (h, k) -> if (h in hashes && chat !in k.chats) k.copy(chats = k.chats + chat) else k } }
    }
    fun branched(agentId: String, from: String, to: String) {
        val (a, b) = chatKey(agentId, from) to chatKey(agentId, to)
        change { all -> if (gone(agentId, to)) all else all.mapValues { (_, k) -> if (a in k.chats && b !in k.chats) k.copy(chats = k.chats + b) else k } }
    }

    fun forgetChats(agentId: String, sessionIds: Collection<String>): Job = sessionIds.mapTo(HashSet()) { chatKey(agentId, it) }.let { them -> forget { it in them } }
    fun forgetAgent(agentId: String): Job = chatKey(agentId, "").let { its -> forget { it.startsWith(its) } }
    /** At the start of the app: an agent's pictures go with it, also if the app was killed in between. [agents]: those there are; null: nobody knows, and all stay. */
    suspend fun onlyOf(agents: suspend () -> Set<String>?) = withContext(io) { turn.withLock {
        agents()?.let { them -> changed(without { it.substringBefore('/') !in them }) }
    } }
    private fun forget(chat: (String) -> Boolean): Job = change(without(chat))
    private fun without(chat: (String) -> Boolean) = { all: Map<String, Kept> -> all.mapValues { (_, k) -> if (k.chats.any(chat)) k.copy(chats = k.chats.filterNot(chat)) else k }.filterValues { it.chats.isNotEmpty() } }

    private fun change(how: (Map<String, Kept>) -> Map<String, Kept>): Job = scope.launch(io) { turn.withLock { changed(how) } }
    private suspend fun changed(how: (Map<String, Kept>) -> Map<String, Kept>) {
        if (!listed()) { later += how; return }
        val next = how(known); if (next != known) save(next)
    }

    /** Makes room: a whole message's pictures at a time, those sent longest ago first. */
    private fun trimmed(all: LinkedHashMap<String, Kept>): Map<String, Kept> {
        fun here() = all.values.filter { it.file != null }
        while (true) {
            val here = here()
            if (here.isEmpty() || here.sumOf { it.disk } <= limit && here.size <= MAX_HERE) break
            val first = here.minOf { it.sent }
            here.filter { it.sent == first }.forEach { all[it.hash] = it.copy(file = null, size = 0, disk = 0) }
        }
        all.values.filter { it.file == null }.sortedByDescending { it.sent }.drop(maxGone).forEach { all.remove(it.hash) }
        return all
    }

    /** The files that aren't named any more go first: that always works, also on a full phone. A list that can't be written is right in memory, and is written with the next change. */
    private fun save(next: Map<String, Kept>) {
        val files = next.values.mapNotNullTo(HashSet()) { it.file }
        known.values.forEach { k -> if (k.file != null && k.file !in files) { broken[k.file] = true; File(dir, k.file).delete() } }
        known.keys.filter { next[it]?.file == null }.let { left -> if (left.isNotEmpty()) previews.snapshot().keys.forEach { n -> if (n.substringBefore(' ') in left) previews.remove(n) } }
        known = next
        val tmp = File(dir, "$INDEX.tmp")
        try { dir.mkdirs(); putWhole(tmp, list, cipher.encrypt(HermesJson.encodeToString(Index.serializer(), Index(next.values.toList()))).toByteArray()) } catch (_: Exception) { } finally { tmp.delete() }
    }

    /** The list was read, or there is none. Until then nothing takes its place. */
    private var whole = false
    /** What was to change in a list that couldn't be read: done as soon as it can. */
    private val later = mutableListOf<(Map<String, Kept>) -> Map<String, Kept>>()

    /** Reads the list if it wasn't yet, asking twice. [anew]: one that is there and can't be made out, though the key store works, is given up. False: it can't be read now. */
    private suspend fun listed(anew: Boolean = false): Boolean {
        if (whole) return true
        (once() ?: run { delay(AGAIN_MS); once() } ?: if (anew && runCatching { list.readText() }.isSuccess && works()) once() ?: Index() else null)?.let(::take)
        return whole
    }

    private fun once(): Index? = try { if (!list.isFile) Index() else cipher.decrypt(list.readText())?.let { HermesJson.decodeFromString(Index.serializer(), it) } } catch (_: Exception) { null }

    /** A file that isn't there: the kill came after it was deleted and before that was written down. */
    private fun take(index: Index) {
        known = index.pictures.associate { it.hash to if (it.file == null || File(dir, it.file).isFile) it else it.copy(file = null, size = 0, disk = 0) }
        whole = true
        val next = later.fold(known) { all, how -> how(all) }
        later.clear()
        if (next != known) save(next)
    }

    /**
     * Files left over from a kill: named neither in the list nor by a message that isn't over ([named]: such a one is still to be put in the
     * list, [sent]). Not while the list can't be read: it may be read the next time.
     */
    suspend fun sweep(named: Set<String>, olderThanMs: Long) = withContext(io) {
        read.await()
        turn.withLock { if (whole) kept.sweep(known.values.mapNotNullTo(HashSet(named)) { it.file } + INDEX, olderThanMs) }
    }

    /** What the file takes from the phone: whole blocks. */
    private fun onDisk(f: File) = (f.length() + BLOCK - 1) / BLOCK * BLOCK

    companion object {
        /** The owner's choice (28 Dec 2026). */
        const val LIMIT = 100_000_000L
        /** So many that had to make room are remembered. */
        const val MAX_GONE = 1_000
        /** However small they are: the list is read whole. */
        private const val MAX_HERE = 2_000
        private const val PREVIEWS = 16_000_000
        private const val INDEX = "list"
        private const val BLOCK = 4_096L
        private const val READY_MS = 2_000L
        private const val AGAIN_MS = 400L

        internal fun sha256(b: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
        /** Its width and height, without drawing it; null: it isn't a picture. */
        internal fun sizeOf(b: ByteArray): Pair<Int, Int>? = BitmapFactory.Options().apply { inJustDecodeBounds = true }.let { o -> BitmapFactory.decodeByteArray(b, 0, b.size, o); (o.outWidth to o.outHeight).takeIf { it.first > 0 && it.second > 0 } }
    }
}
