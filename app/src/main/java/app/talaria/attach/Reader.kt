package app.talaria.attach

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** A file as it was given to us. Untrusted: its name and type are only what the other app says. */
class RawFile(val name: String, val bytes: ByteArray)

/** Reads what the owner picked or shared. Nothing here trusts a type, a name or a size it is told. Off the main thread. */
object Reader {
    /** Once, with the permission that came with it. Only `content:` and never our own files: another app could name them. */
    fun raw(ctx: Context, uri: Uri, wholeMs: Long = WHOLE_MS, beat: () -> Unit = {}): RawFile {
        notOurs(ctx, uri)
        val name = nameOf(ctx, uri)
        return RawFile(cleanName(name), bytes(ctx, uri, wholeMs, beat))
    }
    private fun bytes(ctx: Context, uri: Uri, wholeMs: Long, beat: () -> Unit, through: (InputStream) -> InputStream = { it }): ByteArray =
        try { ctx.contentResolver.openInputStream(uri)?.let(through)?.use { s -> readAll(s, wholeMs = wholeMs, beat = beat) } } catch (e: Refused) { throw e } catch (e: Exception) { null }
            catch (_: OutOfMemoryError) { throw Refused("That's too big for this phone to read.") }
        ?: throw Refused("That couldn't be read.")

    /** WRITE-13: a picture that was pasted, by the same rules. Anything else is refused at its start, not read to its end first. */
    fun pasted(ctx: Context, uri: Uri, wholeMs: Long = WHOLE_MS, beat: () -> Unit = {}): RawFile {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw Refused(ONLY_PICTURES) // a link, say
        notOurs(ctx, uri)
        val b = bytes(ctx, uri, wholeMs, beat, ::OnlyAPicture)
        return if (type(b) == Type.Picture) RawFile("Pasted picture", b) else throw notTaken(b)
    }
    private class OnlyAPicture(s: InputStream) : java.io.FilterInputStream(s) {
        private val start = ByteArray(32); private var n = 0
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { got ->
            val more = minOf(got, start.size - n); if (more <= 0) return@also
            b.copyInto(start, n, off, off + more); n += more
            if (n == start.size && type(start) != Type.Picture) throw notTaken(start)
        }
    }
    /** By its start alone. A BMP or a TIFF is a picture too, only none that is taken. */
    private fun notTaken(b: ByteArray): Refused {
        val bmp = starts(b, 'B'.code, 'M'.code) && b.size >= 18 && b[14] in listOf<Byte>(12, 16, 40, 52, 56, 64, 108, 124) && (15..17).all { b[it] == 0.toByte() } // "BM" can begin a text: the size of its second header can't
        val tiff = listOf(42, 43).any { starts(b, 'I'.code, 'I'.code, it, 0) || starts(b, 'M'.code, 'M'.code, 0, it) }
        return Refused(if (bmp || tiff) OTHER_PICTURE else ONLY_PICTURES)
    }
    const val OTHER_PICTURE = "This kind of picture can't be attached. Try JPEG or PNG."
    const val ONLY_PICTURES = "Only pictures can be pasted. Use + for files."

    private fun notOurs(ctx: Context, uri: Uri) { if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().substringAfterLast('@').startsWith(ctx.packageName)) throw Refused("That can't be read.") }
    private fun nameOf(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    /** 0.0.2 (OUT-13): what the other app calls a file (null: it doesn't say), and whether it starts as a picture does. Only that start is read. */
    class Look(val name: String?, val picture: Boolean)
    fun look(ctx: Context, uri: Uri): Look {
        notOurs(ctx, uri)
        val start = ByteArray(32)
        val n = try { ctx.contentResolver.openInputStream(uri)?.use { s -> var at = 0; while (at < start.size) { val r = s.read(start, at, start.size - at); if (r < 0) break; at += r }; at } } catch (_: Exception) { null } ?: 0
        return Look(nameOf(ctx, uri)?.takeIf { it.isNotBlank() }?.let(::cleanName), type(start.copyOf(n)) == Type.Picture)
    }

    /**
     * Another app's file, read while it keeps sending: one that sends nothing for [READ_MS] is closed under it (its read then
     * fails), so it can't hold up every attachment after it. A big file arriving slowly (from the cloud, on mobile data) is fine, but
     * not one that is still coming after [WHOLE_MS]: a byte now and then would never end.
     */
    internal fun readAll(s: InputStream, quietMs: Long = READ_MS, wholeMs: Long = WHOLE_MS, beat: () -> Unit = {}): ByteArray {
        val gaveUp = java.util.concurrent.atomic.AtomicBoolean()
        fun arm(ms: Long) = watchdog.schedule({ gaveUp.set(true); runCatching { s.close() } }, ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        val end = arm(wholeMs); var stop = arm(quietMs)
        // Looked at here too: closing it may not stop what comes.
        try { return capped(s) { if (gaveUp.get()) throw java.io.IOException("too late"); beat(); stop.cancel(false); stop = arm(quietMs) }.also { if (gaveUp.get()) throw Refused("The other app didn't finish sending it.") } } // closed under it may read as the end: never a part as the whole
        catch (e: java.io.IOException) { if (gaveUp.get()) throw Refused("The other app didn't finish sending it.") else throw e }
        finally { stop.cancel(false); end.cancel(false) }
    }
    private val watchdog = java.util.concurrent.ScheduledThreadPoolExecutor(1) { r -> Thread(r, "talaria-read-watchdog").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
    const val READ_MS = 30_000L
    const val WHOLE_MS = 600_000L

    fun capped(s: InputStream, max: Int = Limits.RAW, tooBig: () -> Refused = { Refused("That's too big: ${max / 1_000_000} MB at most.") }, onChunk: () -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) throw tooBig()
            out.write(buf, 0, n)
            if (n > 0) onChunk() // only data counts as still sending
        }
    }

    /** One short line that can't break out of where it is shown or of the lines around a file's contents. */
    fun cleanName(raw: String?): String = raw.orEmpty().substringAfterLast('/').replace(Regex("\\s+"), " ").filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it == '=' }
        .replace(Regex(" +"), " ").trim().let { if (it.length > 80) it.take(60).trimEnd { c -> c.isHighSurrogate() } + "…" + it.takeLast(16).trimStart { c -> c.isLowSurrogate() } else it }.ifEmpty { "file" }

    enum class Type { Pdf, Picture, Document, Text, Unknown }

    /** More than any text that fits can take up (UTF-16 with Windows line ends: three times what is sent). Longer ones are never decoded: that takes several times their size in memory. */
    private const val LONG = Limits.TEXT_BYTES * 4

    /** By the bytes alone. */
    fun type(b: ByteArray): Type {
        fun at(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it].toInt().toChar() == s[it] }
        return when {
            at(0, "%PDF-") -> Type.Pdf
            b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> Type.Picture
            b.size >= 8 && b[0] == 0x89.toByte() && at(1, "PNG") -> Type.Picture
            at(0, "GIF8") || at(0, "RIFF") && at(8, "WEBP") -> Type.Picture
            at(4, "ftyp") && listOf("heic", "heix", "hevc", "mif1", "msf1", "avif").any { at(8, it) } -> Type.Picture
            Documents.kind(b) != null -> Type.Document
            b.size <= LONG && textOf(b) != null -> Type.Text
            else -> Type.Unknown
        }
    }

    /** Why a file of [Type.Unknown] can't go, in the owner's words. */
    fun whyNot(f: RawFile): String {
        val b = f.bytes
        val marked = b.size >= 2 && (b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() || b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) // UTF-16
        // Text in some format, as far as its start tells: nothing in it that only other files have.
        val texty = marked || (0 until minOf(b.size, LONG)).none { val c = b[it].toInt(); c == 0x7F || c in 0..0x1F && c.toChar() !in "\n\r\t\u000C\u001B" }
        return when {
            b.all { it.toInt().toChar() in " \n\r\t\u000C" } -> "“${f.name}” is empty."
            texty && b.size > LONG -> tooLong(f)
            texty && decoded(b) != null -> if (decoded(b).isNullOrBlank()) "“${f.name}” is empty." else "“${f.name}” has characters in it that a text file doesn't have."
            texty -> "“${f.name}” isn't in a text format Talaria can read. Save it as UTF-8 and try again."
            starts(b, 0xD0, 0xCF, 0x11, 0xE0) -> old(f)
            else -> (if (starts(b, 'P'.code, 'K'.code, 3, 4)) runCatching { Zip(b, Budget(f.name, millis = 5_000)) }.exceptionOrNull() else null).let {
                when (it) { is Damaged -> Documents.damaged(f.name).words; is Refused -> it.words; else -> "“${f.name}” can't be sent yet. Pictures, PDFs, documents and text files can." }
            }
        }
    }
    private fun starts(b: ByteArray, vararg with: Int) = b.size >= with.size && with.indices.all { b[it] == with[it].toByte() }

    /** The box Office kept its files in before 2007. It still puts a new one in it when that gets a password. */
    private fun old(f: RawFile): String {
        fun has(name: String): Boolean { val w = name.toByteArray(Charsets.UTF_16LE); return (0..f.bytes.size - w.size).any { i -> f.bytes[i] == w[0] && w.indices.all { f.bytes[i + it] == w[it] } } }
        return when {
            has("EncryptedPackage") -> locked(f.name).words
            has("WordDocument") -> "“${f.name}” is an old Word file (.doc). Save it as .docx or PDF and attach that."
            has("Workbook") -> "“${f.name}” is an old Excel file (.xls). Save it as .xlsx or PDF and attach that."
            has("PowerPoint Document") -> "“${f.name}” is an old PowerPoint file (.ppt). Save it as .pptx or PDF and attach that."
            else -> "“${f.name}” can't be sent yet. Pictures, PDFs, documents and text files can."
        }
    }
    private fun tooLong(f: RawFile) = "“${f.name}” is too long: text files can be ${Limits.TEXT_BYTES / 1000} kB in all."

    /** Strict UTF-8, or UTF-16 with its mark. */
    private fun decoded(b: ByteArray): String? {
        fun strict(cs: java.nio.charset.Charset, from: Int) = runCatching {
            cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b, from, b.size - from)).toString()
        }.getOrNull()
        return when {
            b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> strict(Charsets.UTF_8, 3)
            b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> strict(Charsets.UTF_16LE, 2)
            b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> strict(Charsets.UTF_16BE, 2)
            else -> strict(Charsets.UTF_8, 0)
        }
    }

    /** Null unless it is plainly text: strict UTF-8 (or UTF-16 with its mark) and no control characters a text doesn't have. */
    fun textOf(b: ByteArray): String? {
        val s = decoded(b) ?: return null
        if (s.isBlank() || s.any { it.isISOControl() && it !in "\n\r\t\u000C\u001B" }) return null
        return s.replace("\r\n", "\n")
    }

    fun text(f: RawFile): ByteArray {
        val b = Parts.defused(textOf(f.bytes) ?: throw Refused("“${f.name}” isn't a text file.")).toByteArray()
        if (b.size > Limits.TEXT_BYTES) throw Refused(tooLong(f))
        return b
    }

    /** Upright, at most [Limits.EDGE] on the long side, a new JPEG without anything the original carried (place, camera, time). */
    fun picture(f: RawFile): ByteArray = jpeg(small(f, Limits.EDGE))

    /** It drawn at most [edge] long, never larger than it is. */
    fun small(f: RawFile, edge: Int): Bitmap =
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(f.bytes))) { d, info, _ ->
                val (w, h) = info.size.width to info.size.height
                if (w <= 0 || h <= 0 || w.toLong() * h > Limits.PIXELS) throw Refused("“${f.name}” has too many pixels.")
                val scale = minOf(1f, edge.toFloat() / maxOf(w, h))
                d.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.isMutableRequired = false
            }
        } catch (e: Exception) { throw refused(e) ?: Refused("“${f.name}” isn't a picture this phone can read.") } catch (e: OutOfMemoryError) { throw Refused("“${f.name}” is too big for this phone.") }

    private fun refused(e: Throwable): Refused? = generateSequence(e) { it.cause }.take(6).filterIsInstance<Refused>().firstOrNull()

    /** On white (a see-through picture would turn black), smaller until it fits. */
    fun jpeg(src: Bitmap): ByteArray {
        var edge = Limits.EDGE
        while (true) {
            val scale = minOf(1f, edge.toFloat() / maxOf(src.width, src.height))
            val w = maxOf(1, (src.width * scale).toInt()); val h = maxOf(1, (src.height * scale).toInt())
            val flat = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(src, null, android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)) }
            for (q in intArrayOf(85, 75, 65, 50)) {
                val out = ByteArrayOutputStream()
                flat.compress(Bitmap.CompressFormat.JPEG, q, out)
                if (out.size() <= Limits.PICTURE_BYTES) return out.toByteArray()
            }
            edge = (edge * 0.8f).toInt()
        }
    }

    /** How many pages it has. */
    fun pdfPages(ctx: Context, f: RawFile): Int = pdf(ctx, f) { it.pageCount }

    /** Those pages (from 0) as pictures. */
    fun pdfPictures(ctx: Context, f: RawFile, pages: IntRange, beat: () -> Unit = {}): List<ByteArray> = pdf(ctx, f) { r ->
        require(pages.first >= 0 && pages.last < r.pageCount && pages.count() in 1..Limits.PICTURES)
        pages.map { n ->
            beat()
            r.openPage(n).use { p ->
                if (p.width <= 0 || p.height <= 0) throw Refused("“${f.name}” can't be read.")
                val scale = Limits.EDGE.toFloat() / maxOf(p.width, p.height)
                val bmp = Bitmap.createBitmap((p.width * scale).toInt().coerceIn(1, Limits.EDGE), (p.height * scale).toInt().coerceIn(1, Limits.EDGE), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                draw(p, bmp)
                jpeg(bmp)
            }
        }
    }

    /** The words of a PDF from page [from] (from 0) on, page by page: as far as [upTo], or until it is far more than can be sent or [forMs] have gone by. */
    internal class PdfRead(val pages: Int, val from: Int, val words: List<String>, val filled: Boolean)
    internal fun pdfWords(ctx: Context, f: RawFile, by: PdfWords, from: Int = 0, upTo: Int = Int.MAX_VALUE, forMs: Long = 20_000, beat: () -> Unit = {}): PdfRead = pdfFile(ctx, f) { fd ->
        by.open(fd).use { r ->
            val end = System.nanoTime() + forMs * 1_000_000; val out = mutableListOf<String>(); var chars = 0; val n = r.pages; var filled = false
            for (i in from..minOf(upTo, n - 1)) {
                beat()
                out += Documents.clean(r.words(i)).also { chars += it.length }
                if (!filled) filled = try { r.filled(i) } catch (_: Exception) { true } // not known: said, too
                if (chars > Budget.CHARS || System.nanoTime() > end) break
            }
            PdfRead(n, from, out, filled)
        }
    }

    /**
     * What was put on top of a PDF's pages after they were made, by its kinds ("FreeText", "Widget"): none of it is among the words of a page. Looked for
     * in the file itself, and in its packed lists of objects; one locked against changes can hide them there. After [forMs] it counts as having everything.
     */
    internal fun onTop(b: ByteArray, forMs: Long = 10_000, beat: () -> Unit = {}): Set<String> {
        val found = HashSet<String>(); val end = System.nanoTime() + forMs * 1_000_000
        fun at(a: ByteArray, w: String, from: Int, end: Int): Int { val c = w[0].code.toByte(); for (i in from..end - w.length) { if (i and 0xFFFFF == 0) beat(); if (a[i] == c && w.indices.all { a[i + it] == w[it].code.toByte() }) return i }; return -1 }
        fun look(a: ByteArray, end: Int) {
            var i = 0
            while (true) {
                i = at(a, "/Subtype", i, end); if (i < 0) return
                i += 8; while (i < end && a[i] in 0..32) i++
                if (i < end && a[i] == '/'.code.toByte()) { val s = i + 1; i = s; while (i < end && i < s + 20 && a[i].toInt().toChar().isLetter()) i++; found += String(a, s, i - s, Charsets.ISO_8859_1) }
            }
        }
        look(b, b.size)
        var i = 0; var room = Budget.TOTAL; val out = ByteArray(1 shl 16); val keep = 40
        while (true) {
            i = at(b, "/ObjStm", i, b.size); if (i < 0) return found; if (System.nanoTime() > end) return found + NOTED
            i += 7; var s = at(b, "stream", i, minOf(b.size, i + 2_000)); if (s < 0) continue
            s += 6; if (s < b.size && b[s] == 13.toByte()) s++; if (s < b.size && b[s] == 10.toByte()) s++
            val z = java.util.zip.Inflater()
            try {
                z.setInput(b, s, b.size - s); var had = 0 // the end of the last piece, so that nothing is missed where two meet
                while (room > 0 && System.nanoTime() < end) { beat(); val n = z.inflate(out, had, out.size - had); if (n <= 0) break; room -= n; look(out, had + n); val k = minOf(keep, had + n); System.arraycopy(out, had + n - k, out, 0, k); had = k }
            } catch (_: java.util.zip.DataFormatException) { } finally { z.end() }
        }
    }
    /** Typed, drawn or stamped onto a page. */
    internal val NOTED = setOf("FreeText", "Ink", "Stamp", "Line", "Square", "Circle", "Polygon", "PolyLine", "StrikeOut", "Caret")
    /** Android is asked to draw all of it that it can. Its PDF part takes out of [RenderParams] what it doesn't know (stamps came with an update, typed notes have a flag of their own since). */
    @SuppressLint("NewApi") // the flags are numbers, and a PDF part without them leaves them out
    private val asked: RenderParams? = if (Build.VERSION.SDK_INT < 35) null else runCatching { RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).setRenderFlags(RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS).build() }.getOrNull()
    /** Which kinds of what is on top of a page come into a picture of it, by the flags that Android kept: none before 15. Of all others it draws nothing. */
    @SuppressLint("NewApi")
    internal fun drawn(kept: Int?): Set<String> = if (kept == null) emptySet() else setOfNotNull("Widget", "FreeText".takeIf { kept and (RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS) != 0 },
        "Highlight".takeIf { kept and RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS != 0 }, "Stamp".takeIf { kept and RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS != 0 })
    @SuppressLint("NewApi")
    internal val DRAWN: Set<String> = drawn(asked?.renderFlags)
    @SuppressLint("NewApi")
    private fun draw(p: PdfRenderer.Page, to: Bitmap) = if (asked == null) p.render(to, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) else p.render(to, null, null, asked)

    private fun <T> pdf(ctx: Context, f: RawFile, use: (PdfRenderer) -> T): T = pdfFile(ctx, f) { fd -> PdfRenderer(fd).use(use) }

    /** Android's PDF part wants a file: it has lost its name before anything is written, so nothing is left whatever happens. */
    private fun <T> pdfFile(ctx: Context, f: RawFile, use: (ParcelFileDescriptor) -> T): T {
        val tmp = File.createTempFile("pdf", null, ctx.noBackupFilesDir)
        val fd = try { ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_WRITE) } finally { tmp.delete() }
        try {
            java.io.FileOutputStream(fd.fileDescriptor).write(f.bytes)
            android.system.Os.lseek(fd.fileDescriptor, 0, android.system.OsConstants.SEEK_SET)
            return use(fd)
        } catch (e: SecurityException) {
            throw locked(f.name)
        } catch (e: Exception) {
            throw refused(e) ?: Refused("“${f.name}” is damaged or isn't a PDF this phone can read.")
        } catch (e: OutOfMemoryError) {
            throw Refused("“${f.name}” is too big for this phone.")
        } finally { runCatching { fd.close() } }
    }
}
