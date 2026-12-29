package app.talaria.attach

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.data.Drafts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Takes what the owner picked or shared into a chat's draft. Belongs to the app, so leaving the screen cuts nothing off. */
class Importer(private val ctx: Context, private val scope: CoroutineScope, private val store: AttachStore, private val drafts: Drafts) {
    /**
     * Something with more in it than goes along by itself: the owner says which of its [pages] (or slides, sheets, parts: [piece]).
     * [words]: they can go as words, of which the first [fits] fit; [pictures]: as pictures. [about]: what is said of it. [from], [to], [asWords]:
     * what is put forward; [wrong]: why the last answer couldn't be followed. [among]: the choices are parts of these (any other can still be typed).
     */
    class Ask(
        val name: String, val pages: Int, val piece: Piece = Piece.Page, val words: Boolean = false, val pictures: Boolean = true, val about: String? = null, val fits: Int = 0,
        val among: IntRange = 1..pages, val from: Int = among.first, val to: Int = minOf(among.last, among.first + Limits.PDF_PAGES - 1), val asWords: Boolean = words, val wrong: String? = null,
    ) {
        /**
         * 0.0.10: what can be chosen with one tap, never empty, the first put forward. As pictures: as many as go at once, from the start, and the last ones; four
         * at most. As words: what fits, and the rest; if it isn't known that any fits, the first page, and the rest.
         */
        fun choices(words: Boolean): List<IntRange> {
            if (words) return fits.coerceIn(1, pages).let { listOfNotNull(1..it, (it + 1..pages).takeIf { r -> !r.isEmpty() }) }
            val (first, last) = among.first to among.last; val by = Limits.PDF_PAGES
            return (List(minOf(3, (last - first + 1) / by)) { i -> first + i * by..first + i * by + by - 1 } + listOf(maxOf(first, last - by + 1)..last)).distinct()
        }
        internal val answer = kotlinx.coroutines.CompletableDeferred<IntRange?>()
        @Volatile internal var answeredWords = false
    }
    var ask by mutableStateOf<Ask?>(null)
        private set
    /** Something being read. It knows which draft it is for, and nobody else does: that can change while it's read. */
    private class Job(key: String) { var key by mutableStateOf(key); var run: kotlinx.coroutines.Job? = null }
    private val jobs = androidx.compose.runtime.mutableStateListOf<Job>()
    fun busy(key: String): Int = jobs.count { it.key == key }
    val idle: Boolean get() = jobs.isEmpty()
    init { drafts.onMoved = { from, to -> jobs.forEach { if (it.key == from) it.key = to } } }
    /** Something to tell the owner. Set by the screen. */
    var say: (String) -> Unit = {}
    /** Something was attached for this agent. Set by the app. */
    var onAttached: (agentId: String) -> Unit = {}
    private val one = Mutex() // one at a time: pictures are big
    /** What reads the words of a PDF; null: this phone can't. */
    internal var pdfWords: PdfWords? = PdfWords.ofThisPhone()
    /** What of a PDF's forms and notes the pictures of its pages show. */
    internal var drawn: Set<String> = Reader.DRAWN
    internal var quietMs = Guarded.QUIET_MS
    internal var wholeMs = Reader.WHOLE_MS
    internal var pdfPages: (RawFile) -> Int = { Reader.pdfPages(ctx, it) }
    internal var pdfPictures: (RawFile, IntRange, () -> Unit) -> List<ByteArray> = { f, pages, beat -> Reader.pdfPictures(ctx, f, pages, beat) }
    /** Android's PDF part takes one caller at a time and can't be stopped: while it hangs in one file, every other would hang behind it. */
    @Volatile private var stuck: Thread? = null
    /** Where a PDF that went in as words came from: for as long as the app runs, its pages can still be sent as pictures instead. */
    private val sources = androidx.compose.runtime.mutableStateMapOf<String, Source>()
    /** [chosen]: the pages the owner chose of its [pages] (from 0); null: all of it went in. */
    private class Source(val uri: Uri, val chosen: IntRange?, val pages: Int)

    fun add(key: String, uris: List<Uri>) = uris.take(Limits.ITEMS).forEach { uri -> work(key, { read(uri) }) { job, f -> take(job, f, uri) } }
        .also { if (uris.size > Limits.ITEMS) say("At most ${Limits.ITEMS} things fit in one message.") }

    /** A photo the phone's camera app just wrote for us. It is deleted as soon as it's read. */
    fun addPhoto(key: String, f: File) = work(key, { CameraFiles.taking(f) { RawFile("photo.jpg", it.inputStream().use { s -> Reader.capped(s) }) } })

    /** 1.11.1 (#118): a photo kept in Collected, copied into this box (Collected keeps its own until it runs out or is removed). */
    fun addKept(key: String, read: suspend () -> ByteArray?) = work(key, { RawFile("photo.jpg", read() ?: throw Refused("A photo has gone from Saved (it ran out or was removed).")) })

    /**
     * WRITE-13: pictures pasted into the box, or put there by the keyboard. [letGo]: the permission to read them isn't needed any more. Called once,
     * whatever came of them: attached, refused, or called off.
     */
    fun addPasted(key: String, uris: List<Uri>, letGo: () -> Unit = {}) {
        val some = uris.take(Limits.ITEMS); val left = java.util.concurrent.atomic.AtomicInteger(some.size)
        some.forEach { uri ->
            work(key, { Guarded.run("The other app didn't finish sending it.", quietMs) { beat -> Reader.pasted(ctx, uri, wholeMs, beat) } }, ended = { if (left.decrementAndGet() == 0) letGo() })
        }
        if (uris.size > Limits.ITEMS) say("At most ${Limits.ITEMS} things fit in one message.")
    }

    /** A PDF that went in as words: its pages can still go as pictures. */
    fun canBePictures(a: Attached): Boolean = a.id in sources
    /** The pages of [a] as pictures, in its place: those the owner chose, no others. It is read once more, and stays as it is if that fails. */
    fun asPictures(key: String, a: Attached) {
        val from = sources[a.id] ?: return
        work(key, { read(from.uri) }) { job, f ->
            if (guarded(f.name) { Reader.type(f.bytes) } != Reader.Type.Pdf) throw Refused("“${f.name}” isn't the same file any more. Attach it again.")
            val n = guardedPdf(f.name) { pdfPages(f) }
            if (n < 1) throw Refused("“${f.name}” has no pages.")
            // Page 2 of it as it was: with more or fewer pages now, page 2 may be another one.
            if (from.chosen != null && n != from.pages) throw Refused("“${f.name}” isn't the same file any more. Attach it again.")
            val all = from.chosen ?: (0 until n)
            val range = if (all.count() <= Limits.PDF_PAGES) all else asked(Ask(f.name, n, among = all.first + 1..all.last + 1))?.first ?: return@work
            pages(job, f, range, n, a)
        }
    }

    // ---- 0.0.2 (OUT-13): shared pictures, for the sheet that asks where they go and for Saved. Not behind [one]: a question about a PDF can hold that for as long as it is open. ----

    private val shares = Mutex() // these two hold one whole file at a time between them
    /** What the other app calls it, and whether it is a picture; null: it couldn't be looked at. */
    suspend fun look(uri: Uri): Reader.Look? = try { Guarded.run("", quietMs) { Reader.look(ctx, uri) } } catch (_: Refused) { null }
    /** It as a small picture, only to be shown; null: it can't be read. */
    suspend fun thumbnail(uri: Uri): android.graphics.Bitmap? = try { shares.withLock { val f = read(uri); guarded(f.name) { Reader.small(f, 256) } } } catch (_: Refused) { null }
    /** Each made small and stripped, as every picture is ([Reader.picture]). One that can't be: [Refused], and none of them. */
    suspend fun pictures(uris: List<Uri>): List<ByteArray> = uris.map { uri -> shares.withLock { val f = read(uri); guarded(f.name) { Reader.picture(f) } } }

    /** The share that is being put in Saved. Known here, not by the sheet: the lock hides that, and then nothing starts it twice. */
    var saving by mutableStateOf<Any?>(null)
        private set
    private var savingJob: kotlinx.coroutines.Job? = null
    fun save(share: Any, work: suspend () -> Unit) {
        if (saving != null) return
        saving = share
        savingJob = scope.launch { try { work() } finally { saving = null } }
    }
    /** Dismissed, or sent to a chat instead: what isn't in Saved yet doesn't go there. */
    fun dontSave(share: Any) { if (saving === share) savingJob?.cancel() }

    /** What is still being read for this box isn't wanted any more. */
    fun cancel(key: String) = jobs.filter { it.key == key }.forEach { it.run?.cancel() }

    private suspend fun read(uri: Uri) = Guarded.run("The other app didn't finish sending it.", quietMs) { beat -> Reader.raw(ctx, uri, wholeMs, beat) }
    private suspend fun <T> guarded(name: String, block: (() -> Unit) -> T): T = Guarded.run("“$name” takes too long to read on this phone.", quietMs, block = block)
    private suspend fun <T> guardedPdf(name: String, block: (() -> Unit) -> T): T {
        stuck?.let { t -> withContext(Dispatchers.IO) { t.join(minOf(quietMs, 5_000)) } } // called off, it mostly ends at once
        if (stuck?.isAlive == true) throw Refused("A PDF before this one got stuck, so “$name” can't be read now. Close Talaria and open it again. Other files can be attached.")
        return Guarded.run("“$name” takes too long to read on this phone.", quietMs, stuck = { stuck = it }, block = block)
    }

    /** [ended]: whatever came of it, also if it was called off before its turn. */
    private fun work(key: String, read: suspend () -> RawFile, ended: () -> Unit = {}, then: suspend (Job, RawFile) -> Unit = { job, f -> take(job, f, null) }) {
        val job = Job(key).also { jobs += it }
        job.run = scope.launch {
            try {
                one.withLock { then(job, withContext(Dispatchers.IO) { read() }) }
            } catch (e: Refused) { say(e.words) } catch (e: java.io.IOException) { say("That couldn't be read.") } catch (e: IllegalStateException) { if (e is kotlinx.coroutines.CancellationException) throw e; say("That couldn't be kept on the phone.") }
            catch (_: OutOfMemoryError) { say("That's too big for this phone.") }
            finally { jobs.remove(job) }
        }.also { it.invokeOnCompletion { ended() } }
    }

    private suspend fun take(job: Job, f: RawFile, uri: Uri?) {
        when (guarded(f.name) { Reader.type(f.bytes) }) {
            Reader.Type.Picture -> keep(job, listOf(guarded(f.name) { Triple(f.name, Attached.Kind.Picture, Reader.picture(f)) }))
            Reader.Type.Text -> keep(job, listOf(guarded(f.name) { Triple(f.name, Attached.Kind.Text, Reader.text(f)) }))
            Reader.Type.Document -> {
                val w = guarded(f.name) { beat -> Documents.read(f, beat).let { w -> Words(w.piece, w.parts.map { beat(); Documents.clean(it) }, w.left.map(Documents::clean)) } }
                words(job, f.name, Told(w.piece, w.parts.size, w.parts, { _, _ -> w.left }) { r -> w.parts.subList(r.first, r.last + 1) })
            }
            Reader.Type.Pdf -> pdf(job, f, uri)
            Reader.Type.Unknown -> throw Refused(guarded(f.name) { Reader.whyNot(f) })
        }
    }

    /** As words when it has them, else as pictures of its pages. */
    private suspend fun pdf(job: Job, f: RawFile, uri: Uri?) {
        val read = pdfWords?.let { by -> guardedPdf(f.name) { beat -> Reader.pdfWords(ctx, f, by, beat = beat) } }
        val n = read?.pages ?: guardedPdf(f.name) { pdfPages(f) }
        if (n < 1) throw Refused("“${f.name}” has no pages.")
        val onTop = if (read == null) emptySet() else guarded(f.name) { beat -> Reader.onTop(f.bytes, beat = beat) }
        var more = read != null && (read.filled || onTop.any { it in Reader.NOTED })
        fun left() = listOfNotNull(ON_TOP.takeIf { more }, Docx.COMMENTS.takeIf { "Text" in onTop })
        val good = read?.words.orEmpty().count(::hasWords)
        val mostly = read != null && good * 2 >= read.words.size && good > 0
        // A form that is filled in goes as pictures where they show what is in it: its words alone would be an empty one. The same for a note typed on a page.
        val seen = read != null && ((read.filled && "Widget" in drawn) || onTop.any { it in Reader.NOTED && it in drawn })
        if (read != null && (mostly || (good > 0 && n > Limits.PDF_PAGES)) && !(seen && n <= Limits.PDF_PAGES)) {
            val told = Told(Piece.Page, n, read.words.mapIndexed { i, s -> page(i, s) }, { r, parts -> left() + bare(r.zip(parts).filter { (_, s) -> !hasWords(s.substringAfter('\n')) }.map { it.first }) }) { r ->
                if (r.last < read.words.size) r.map { page(it, read.words[it]) } else guardedPdf(f.name) { beat -> Reader.pdfWords(ctx, f, pdfWords!!, r.first, r.last, beat = beat) }.let { rest ->
                    more = more || rest.filled; if (rest.words.size < r.count()) null else rest.words.mapIndexed { i, s -> page(r.first + i, s) } }
            }
            return words(job, f.name, told, uri, pictures = { r -> pages(job, f, r, n) }, mostly = mostly, few = if (mostly || read.words.size < n) null else good)
        }
        // The next one is only read once this one is answered: a file can be big, and only one is ever in memory.
        val range = if (n <= Limits.PDF_PAGES) 0 until n else asked(Ask(f.name, n, about = if (read != null) "with few or no words in them" else null))?.first ?: return
        pages(job, f, range, n)
    }
    /** Enough to be more than a page number or what a scanner took a stain for. */
    private fun hasWords(page: String) = page.count { it.isLetterOrDigit() } >= 20
    private fun page(i: Int, words: String) = Documents.mark("Page ${i + 1}") + words.ifBlank { "(no words on this page)" }
    private val ON_TOP = "Anything filled in, typed or drawn on top of its pages is left out."
    private val SOME_ON_TOP = "Some of what was drawn or stamped on its pages is left out."
    private fun bare(pages: List<Int>) = if (pages.isEmpty()) emptyList() else listOf(if (pages.size == 1) "Page ${pages[0] + 1} has few or no words." else "Pages ${Documents.list(pages.map { it + 1 })} have few or no words.")

    /** What there is to say of a file in words: [n] parts, the first of them [read]; [left]: what stays behind of some of them; [more]: the words of any (null: too much). */
    private class Told(val piece: Piece?, val n: Int, val read: List<String>, val left: (IntRange, List<String>) -> List<String>, val more: suspend (IntRange) -> List<String>?)

    private fun room(job: Job) = Limits.TEXT_BYTES - drafts[job.key].files.filter { it.kind == Attached.Kind.Text }.sumOf { it.bytes }

    private suspend fun words(job: Job, name: String, t: Told, uri: Uri? = null, pictures: (suspend (IntRange) -> Unit)? = null, mostly: Boolean = true, few: Int? = null) {
        fun whole(parts: List<String>, r: IntRange): ByteArray = ("(Only the words of this file. Its pictures and charts are not here. " + t.left(r, parts).joinToString(" ")).trimEnd().plus(")\n\n").plus(parts.joinToString("\n\n")).toByteArray()
        suspend fun put(called: String, parts: List<String>, r: IntRange) {
            val kept = keep(job, listOf(Triple(called, Attached.Kind.Text, whole(parts, r))), words = true, left = t.left(r, parts).joinToString(" ").ifEmpty { null })
            if (kept != null && uri != null) sources[kept.first().id] = Source(uri, r.takeIf { it != 0 until t.n }, t.n)
        }
        val everything = 0 until t.n
        val all = if (t.read.size == t.n) whole(t.read, everything) else null
        if (all != null && all.size <= room(job) && mostly) return put(name, t.read, everything)
        if (t.piece == null || t.n == 1) throw Refused("“$name” has too much text: ${Limits.TEXT_BYTES / 1000} kB fit in one message, with all its files. Save the part you need as a file of its own.")
        var size = 400; val fits = t.read.takeWhile { size += it.toByteArray().size + 2; size <= room(job) }.size
        val tooLong = all == null || all.size > room(job)
        val known = if (tooLong) fits.coerceAtMost(t.n - 1) else t.n
        val about = listOfNotNull(few?.let { "but words only on $it of them" }, if (tooLong) "more text than fits in one message" else null).joinToString(" and ").ifEmpty { null }
        var ask = Ask(name, t.n, t.piece, words = true, pictures = pictures != null, about = about, fits = known, to = if (mostly) known.coerceAtLeast(1) else minOf(t.n, Limits.PDF_PAGES), asWords = mostly)
        while (true) {
            val (r, asWords) = asked(ask) ?: return
            if (!asWords) return pictures!!(r)
            val parts = t.more(r)
            val said = if (r.count() == 1) "${t.piece.one} ${r.first + 1}" else "${t.piece.many} ${r.first + 1} to ${r.last + 1}"
            if (parts != null && whole(parts, r).size <= room(job)) return put("$name, $said", parts, r)
            ask = Ask(name, t.n, t.piece, words = true, pictures = pictures != null, about = about, fits = known, from = r.first + 1, to = r.last + 1, wrong = said.replaceFirstChar { it.uppercase() } + (if (r.count() == 1) " has" else " have") + " too much text for one message.")
        }
    }

    /** The owner's choice (from 0), and whether it goes as words. Null: leave it. */
    private suspend fun asked(a: Ask): Pair<IntRange, Boolean>? { ask = a; return try { a.answer.await()?.let { it to a.answeredWords } } finally { if (ask === a) ask = null } }

    /** [of]: how many it has. */
    private suspend fun pages(job: Job, f: RawFile, range: IntRange, of: Int, instead: Attached? = null) {
        // Before any work: they have to fit.
        tooMuch(drafts[job.key].files.filter { it.id != instead?.id } + range.map { Attached("", "", Attached.Kind.Picture, Limits.PICTURE_BYTES) })?.let { throw Refused(it) }
        val done = guardedPdf(f.name) { beat -> pdfPictures(f, range, beat) }
        val lost = guarded(f.name) { beat -> Reader.onTop(f.bytes, beat = beat) } - drawn
        val left = listOfNotNull(if (lost.none { it == "Widget" || it in Reader.NOTED }) null else if (drawn.isEmpty()) ON_TOP else SOME_ON_TOP, Docx.COMMENTS.takeIf { "Text" in lost }).joinToString(" ").ifEmpty { null }
        keep(job, done.mapIndexed { i, b -> Triple("${f.name}, page ${range.first + i + 1}", Attached.Kind.Picture, b) }, left = left, instead = instead, from = range.first + 1, of = of)
    }

    /** The owner's answer to [ask]: from and to as they are printed, from 1. Null: leave it. */
    fun answer(range: IntRange?, words: Boolean = false) {
        val a = ask ?: return
        require(range == null || (range.first >= 1 && range.last <= a.pages && !range.isEmpty() && if (words) a.words else a.pictures && range.count() <= Limits.PDF_PAGES))
        ask = null
        a.answeredWords = words
        a.answer.complete(range?.let { it.first - 1..it.last - 1 })
    }

    private val FULL = "That couldn't be kept on the phone. Is it full?"
    /** Into the box and saved, or not at all: from here on nobody can call it off. [instead]: what they take the place of. [of]: these are a PDF's pages, of so many, [from] this one on. What was kept, or null if its box, or [instead], has gone. */
    private suspend fun keep(job: Job, what: List<Triple<String, Attached.Kind, ByteArray>>, words: Boolean = false, left: String? = null, instead: Attached? = null, from: Int = 0, of: Int = 0): List<Attached>? = withContext(kotlinx.coroutines.NonCancellable) {
        // Taken out while its pages were being drawn: they aren't wanted either.
        if (instead != null && drafts[job.key].files.none { it.id == instead.id }) return@withContext null
        tooMuch(drafts[job.key].files.filter { it.id != instead?.id } + what.map { Attached("", "", it.second, it.third.size) })?.let { throw Refused(it) }
        val kept = mutableListOf<Attached>()
        val file = if (of > 0) java.util.UUID.randomUUID().toString() else null
        try { withContext(Dispatchers.IO) { what.mapTo(kept) { (n, k, b) -> store.put(n, k, b).copy(words = words, left = left, file = file, page = if (file == null) 0 else from + kept.size, pages = of) } } } catch (e: java.io.IOException) { store.drop(kept); throw Refused(FULL) } catch (e: IllegalStateException) { store.drop(kept); throw e }
        drafts.loaded()
        val to = job.key
        var replaced = false
        drafts.update(to) { d -> replaced = d.files.any { it.id == instead?.id }; d.copy(files = if (replaced) d.files.flatMap { if (it.id == instead?.id) kept else listOf(it) } else if (instead == null) d.files + kept else d.files) }
        if (drafts[to].files.none { it.id == kept.first().id }) { store.drop(kept); return@withContext null } // the chat or agent went meanwhile ([Drafts.forgetAgent]), or [instead]
        // Attached is what has been saved: it would be gone after a restart, and until this is over nothing can be sent.
        try { do { val at = job.key; drafts.flush() } while (job.key != at) } catch (e: java.io.IOException) {
            if (replaced) drafts.update(job.key) { it.copy(files = it.files + instead!!) }
            kept.forEach { remove(job.key, it) }; throw Refused(FULL)
        }
        if (replaced) { sources.remove(instead!!.id); free(listOf(instead)) }
        onAttached(job.key.substringBefore('/'))
        kept
    }

    /** Out of the box. Its bytes go when nothing else refers to it: it may be a message's by now. */
    fun remove(key: String, a: Attached) = remove(key, listOf(a))
    /** All of them at once. */
    fun remove(key: String, items: List<Attached>) {
        val ids = items.mapTo(HashSet()) { it.id }
        drafts.update(key) { d -> d.copy(files = d.files.filterNot { it.id in ids }) }
        ids.forEach(sources::remove)
        free(items)
    }

    /** Their bytes, as far as no box and no message has them. */
    fun free(items: List<Attached>) {
        if (items.isNotEmpty()) scope.launch { try { drafts.unreferred(items) { store.drop(it) } } catch (_: java.io.IOException) { } } // storage can't be read: the next start
    }
}
