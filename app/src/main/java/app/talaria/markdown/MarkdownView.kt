package app.talaria.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.common.CopyIcon
import app.talaria.ui.common.IconTap
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import app.talaria.links.Pages
import app.talaria.links.WebAddress
import app.talaria.ui.common.LocalToaster
import androidx.compose.material3.Text

internal val body get() = TextStyle(fontFamily = Inter, fontSize = 15.5.sp, lineHeight = 24.5.sp, color = T.text, textDirection = androidx.compose.ui.text.style.TextDirection.Content) // Arabic or Hebrew runs its own way

/** What the text around it knows: the turn's pages, and how to open a link. */
internal class Ctx(private val known: State<Pages>, val open: (WebAddress) -> Unit, val onCopied: () -> Unit) {
    val pages: Pages get() = known.value

    /** They are known only once the reply has ended. No address is without a "/", so only a text with one looks at them, and is read again then. */
    fun pagesFor(text: String): Pages = if ('/' in text) pages else Pages.None
}

/**
 * 1.10.0: where a chat keeps which of a turn's code blocks are wrapped, by the turn's key and the block's place in its text,
 * so Wrap outlasts the turn moving into the history. Without one (outside a chat's turns) a block keeps its own.
 */
class CodeWraps(private val wrapped: MutableMap<String, Boolean>, private val of: State<String>) {
    /** The turn it is now: a task's reply goes on as the finished turn's. */
    internal val turn: String get() = of.value
    operator fun get(place: Int) = wrapped["$turn#$place"] == true
    operator fun set(place: Int, on: Boolean) { wrapped["$turn#$place"] = on }
    /** READ-13: a block that was seen coming in with its header keeps it, so nothing moves as its reply ends. Kept with the others. */
    fun headed(place: Int) = wrapped["$turn#$place-headed"] == true
    fun keepHeader(place: Int) { wrapped["$turn#$place-headed"] = true }
}
val LocalCodeWraps = androidx.compose.runtime.compositionLocalOf<CodeWraps?> { null }

/** How many code blocks, and how many tables, are above a block, quotes included: its first one's place for [CodeWraps] and [OpenTable]. */
private data class Above(val codes: Int, val tables: Int) {
    fun past(b: MdBlock): Above = if (b is MdBlock.Code) copy(codes = codes + 1) else if (b is MdBlock.Table) copy(tables = tables + 1) else if (b is MdBlock.Quote) b.blocks.fold(this) { a, inner -> a.past(inner) } else this
}
private fun List<MdBlock>.places(from: Above = Above(0, 0)): List<Above> = runningFold(from) { a, b -> a.past(b) }
internal fun tablesOf(blocks: List<MdBlock>): List<MdBlock.Table> = blocks.flatMap { if (it is MdBlock.Table) listOf(it) else if (it is MdBlock.Quote) tablesOf(it.blocks) else emptyList() }

/**
 * Renders an agent's answer. While it comes in only its end is read again, and only what changed is drawn again. Every link
 * shows the site it really opens. [pages] are what the turn's steps returned; only known once it has finished.
 */
@Composable
fun MarkdownView(text: String, modifier: Modifier = Modifier, pages: Pages = Pages.None, complete: Boolean = true, onCopied: () -> Unit = {}) {
    val reply = remember { GrowingReply() }
    val blocks = remember(text) { reply.read(text) }
    val open = rememberOpenLink()
    val copied by rememberUpdatedState(onCopied)
    // The same one while a reply comes in and as it ends: a new one would read every finished paragraph again at each word, and end a selection in it.
    val known = rememberUpdatedState(pages)
    val ctx = remember(open) { Ctx(known, open) { copied() } }
    val places = remember(blocks) { blocks.places() }
    app.talaria.ui.common.AskableSelection { // #55: in a chat, selected words can also be asked about
        Column(modifier) {
            blocks.forEachIndexed { i, b ->
                if (i > 0) Spacer(Modifier.height(gap(blocks[i - 1], b)))
                // Each a layer of its own: as the reply grows, or goes up, the finished ones are only put elsewhere, not drawn again.
                Box(Modifier.graphicsLayer()) { Block(b, ctx, places[i], growing = !complete && i == blocks.lastIndex) }
            }
        }
    }
}

/** Space between two blocks: more above a heading, less between a heading or lead-in and what it introduces. */
private fun gap(above: MdBlock, below: MdBlock) = when {
    below is MdBlock.Heading -> if (above is MdBlock.Heading) 12.dp else 24.dp
    above is MdBlock.Heading -> 10.dp
    above is MdBlock.Rule || below is MdBlock.Rule -> 18.dp
    below is MdBlock.ListBlock && above is MdBlock.Paragraph -> 10.dp
    else -> 16.dp
}

/** Opens a link in the phone's browser. A phone with none says so instead of crashing. */
@Composable
internal fun rememberOpenLink(): (WebAddress) -> Unit {
    val uri = LocalUriHandler.current
    val toaster = LocalToaster.current
    return remember(uri, toaster) { { a -> runCatching { uri.openUri(a.url) }.onFailure { toaster.show("This phone has no app to open links.") } } }
}

/** What stands before each item. Numbers count per nesting level: "1. A / - x / 2. B" stays 1, 2. */
internal fun markers(items: List<ListItem>): List<String> {
    val counters = IntArray(4)
    return items.map { item ->
        for (d in item.depth + 1 until counters.size) counters[d] = 0
        if (item.ordered) counters[item.depth] = if (counters[item.depth] == 0) (item.number ?: 1) else counters[item.depth] + 1 // a ticked step counts too
        when {
            item.checked == true -> "☑"
            item.checked == false -> "☐"
            item.ordered -> "${counters[item.depth]}."
            else -> "•"
        }
    }
}

/** [growing]: the reply's end, and more of it may follow. */
@Composable
private fun Block(b: MdBlock, ctx: Ctx, above: Above, growing: Boolean) {
    when (b) {
        is MdBlock.Paragraph -> Rich(b.text, body, ctx, growing = growing)
        is MdBlock.Heading -> HeadingBlock(b, ctx)
        is MdBlock.Code -> CodeBlock(b.text, ctx.onCopied, b.lang, place = above.codes, growing = growing)
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val markers = remember(b) { markers(b.items) }
            b.items.forEachIndexed { idx, item ->
                // The text has its own column, so wrapped lines hang under it at any font size.
                Row(Modifier.padding(start = (item.depth * 18).dp)) {
                    // Not selected with the text: it would be copied as a line of its own.
                    DisableSelection { Text(markers[idx], style = body.copy(color = T.text3, fontFeatureSettings = "tnum"), modifier = Modifier.widthIn(min = 20.dp).padding(end = 8.dp)) }
                    Rich(item.text, body, ctx, Modifier.weight(1f), growing = growing && idx == b.items.lastIndex)
                }
            }
        }
        // The gold bar is only ever a quote the agent wrote.
        // Drawn, not laid out beside it: a table inside can't be asked for its height.
        is MdBlock.Quote -> Column(Modifier.drawBehind {
            drawRoundRect(T.gold, topLeft = androidx.compose.ui.geometry.Offset(if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - 3.dp.toPx() else 0f, 0f), size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
        }.padding(start = 16.dp)) {
            val places = remember(b, above) { b.blocks.places(above) }
            b.blocks.forEachIndexed { i, inner -> if (i > 0) Spacer(Modifier.height(gap(b.blocks[i - 1], inner))); Block(inner, ctx, places[i], growing && i == b.blocks.lastIndex) }
        }
        is MdBlock.Table -> TableBlock(b, ctx, above.tables)
        MdBlock.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(T.line))
    }
}

@Composable
private fun HeadingBlock(b: MdBlock.Heading, ctx: Ctx) {
    val size = when (b.level) { 1 -> 21.sp; 2 -> 18.5.sp; else -> 16.5.sp }
    Row(Modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
        b.severity?.let { sev ->
            val (fg, bg) = when (sev) {
                Severity.Critical -> T.sevCritical
                Severity.High -> T.sevHigh
                Severity.Medium -> T.sevMedium
                Severity.Low -> T.sevLow
            }
            Text(
                sev.name.uppercase(),
                style = TextStyle(fontFamily = Inter, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp, color = fg),
                modifier = Modifier.background(bg, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Box(Modifier.width(10.dp))
        }
        Rich(b.text, body.copy(fontSize = size, fontWeight = FontWeight.SemiBold, lineHeight = (size.value * 1.35).sp, letterSpacing = (-0.2).sp, color = T.heading), ctx)
    }
}

/** #56: the words "Find in chat" looks for, when it's open: matches are marked where they're shown. */
val LocalFindWords = androidx.compose.runtime.compositionLocalOf { "" } // read where marked: only those redraw as the words change

/** How a match is marked: a light ground and a line under it; the text keeps its own colour (readable in every palette). */
@Composable
fun findMark(): SpanStyle = SpanStyle(background = T.goldTint, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)

/** What Find looks for: [words] in any case, with any white space between them (a line break, or what keeps a site's label together). Null with no words. */
fun findPattern(words: String): Regex? = words.split(Regex("[\\s\u00A0]+")).filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
    ?.let { w -> Regex(w.joinToString("[\\s\\u00A0]+") { Regex.escape(it) }, RegexOption.IGNORE_CASE) }

/** [s] with every match of [words] marked by [style]; as it was with no words or no match. */
fun markMatches(s: AnnotatedString, words: String, style: SpanStyle): AnnotatedString {
    val found = findPattern(words)?.findAll(s.text)?.toList().orEmpty()
    if (found.isEmpty()) return s
    val b = AnnotatedString.Builder(s)
    found.forEach { b.addStyle(style, it.range.first, it.range.last + 1) }
    return b.toAnnotatedString()
}

/** The words of [text] as [MarkdownView] draws them, for Find. Each piece it draws is apart, by a character nobody can look for. */
fun drawnWords(text: String, pages: Pages = Pages.None): String {
    val out = StringBuilder()
    fun add(s: String) { if (out.isNotEmpty()) out.append('\u0000'); out.append(s) }
    fun walk(b: MdBlock) {
        when (b) {
            is MdBlock.Paragraph -> add(inline(b.text, pages).text)
            is MdBlock.Heading -> { b.severity?.let { add(it.name) }; add(inline(b.text, pages).text) }
            is MdBlock.Code -> add(untabbed(b.text))
            is MdBlock.ListBlock -> b.items.forEach { add(inline(it.text, pages).text) }
            is MdBlock.Quote -> b.blocks.forEach(::walk)
            is MdBlock.Table -> (listOf(b.header) + b.rows).forEach { r -> r.forEach { add(inline(it, pages).text) } }
            MdBlock.Rule -> Unit
        }
    }
    MarkdownParser.parse(text).forEach(::walk)
    return out.toString()
}

/** Code as it is drawn: a tab has no width of its own here. Copy keeps it. */
private fun untabbed(code: String) = code.replace("\t", "    ")

/** A run of text with its links: site labels are drawn as small pills behind real, selectable text. */
@Composable
internal fun Rich(text: String, style: TextStyle, ctx: Ctx, modifier: Modifier = Modifier, /** More of it may follow. */ growing: Boolean = false, align: TextAlign = TextAlign.Start) {
    val pages = ctx.pagesFor(text)
    val read = remember(text, growing, pages) { InlineParser.parse(text, pages, !growing) }
    // By what was read: where the reply's end, or its pages, change nothing in it, it stays the same text and isn't laid out again.
    val parsed = remember(read, ctx, T.palette) { drawnOf(read, ctx.open) }
    val find = LocalFindWords.current
    val mark = findMark()
    val shown = remember(parsed, find, mark) { markMatches(parsed, find, mark) } // parsed once; only the marks follow the words
    val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
    val piece = rememberPiece()
    val pills = remember(shown) { shown.getStringAnnotations(PILL, 0, shown.length) }
    val codes = remember(shown) { shown.getStringAnnotations(CODE, 0, shown.length) }
    Text(
        shown, style = style, textAlign = align, onTextLayout = { piece?.text = it; if (pills.isNotEmpty() || codes.isNotEmpty()) layout.value = it },
        modifier = modifier.then(if (pills.isEmpty() && codes.isEmpty()) Modifier else Modifier.drawBehind {
            val l = layout.value?.takeIf { it.layoutInput.text == shown } ?: return@drawBehind
            val size = (if (style.fontSize.isSp) style.fontSize else body.fontSize).toPx() * PILL_SIZE
            // A little room around code, drawn and not written: spaces would be copied with it.
            val room = 3.dp.toPx()
            codes.forEach { c -> lineBoxes(l, c.start, c.end).forEach { (_, r) -> drawRect(T.surface3, androidx.compose.ui.geometry.Offset(r.left - room, r.top), androidx.compose.ui.geometry.Size(r.width + 2 * room, r.height)) } }
            pills.forEach { p -> pillBoxes(l, p.start, p.end, size).forEach { drawRoundRect(T.surface3, it.topLeft, it.size, CornerRadius(it.height / 2)) } }
        }).then(if (piece == null) Modifier else Modifier.onPlaced { piece.at = it }),
    )
}

/** One box per line the text from [start] to [end] covers, with the line, so one that wraps still looks right. */
private fun lineBoxes(l: TextLayoutResult, start: Int, end: Int): List<Pair<Int, Rect>> = (l.getLineForOffset(start)..l.getLineForOffset((end - 1).coerceAtLeast(start))).mapNotNull { line ->
    val a = maxOf(start, l.getLineStart(line))
    val b = minOf(end, l.getLineEnd(line, visibleEnd = true))
    if (b <= a) return@mapNotNull null
    val first = l.getBoundingBox(a)
    val lastBox = l.getBoundingBox(b - 1)
    line to Rect(minOf(first.left, lastBox.left), l.getLineTop(line), maxOf(first.right, lastBox.right), l.getLineBottom(line))
}

private fun pillBoxes(l: TextLayoutResult, start: Int, end: Int, size: Float): List<Rect> = lineBoxes(l, start, end).map { (line, r) ->
    val h = size * 1.62f
    val mid = l.getLineBaseline(line) - size * 0.34f // the middle of the small letters, not of the line
    Rect(r.left, mid - h / 2, r.right, mid + h / 2)
}

/**
 * What a code block's width is measured on. The font is monospaced, so for plain ASCII the line with the most characters is
 * the widest. A tab, or anything else (double-width CJK, emoji), isn't one character's width: then the whole block.
 */
internal fun widthSample(code: String): String =
    if (code.all { it == '\n' || it.code in 0x20..0x7E }) code.lineSequence().maxByOrNull { it.length }.orEmpty() else code

@Composable
fun CodeBlock(code: String, onCopied: () -> Unit, lang: String? = null, place: Int = -1, /** The end of a reply still coming in: more lines may follow. */ growing: Boolean = false) {
    val copy = app.talaria.ui.chat.rememberGuardedCopy(onCopied)
    val style = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 19.5.sp, color = T.text)
    // 1.10.0: long lines can wrap to the screen, kept by the chat per turn and block (also while a reply streams into it, and
    // when the turn moves into the history), else by the block itself. Copy always takes the code as it was sent.
    val kept = LocalCodeWraps.current?.takeIf { place >= 0 }
    var own by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val wrap = if (kept != null) kept[place] else own
    // READ-13: whether it stays short isn't known while it comes in. It has its header then, and keeps it until the chat is opened again.
    var ownHeader by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val headed = growing || ownHeader || kept?.headed(place) == true
    androidx.compose.runtime.SideEffect { if (growing) { if (kept != null) { if (!kept.headed(place)) kept.keepHeader(place) } else ownHeader = true } }
    val setWrap = { on: Boolean -> if (kept != null) kept[place] = on else own = on }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = with(LocalDensity.current) { (maxWidth - 28.dp).toPx() }
        val measurer = rememberTextMeasurer()
        // Only a block wider than the screen offers Wrap, measured again only when what decides it changes, not with every word.
        val drawn = remember(code) { untabbed(code) }
        val sample = remember(drawn) { widthSample(drawn) }
        val wide = remember(sample, room, style) { measurer.measure(sample, style, softWrap = false).size.width > room }
        val find = LocalFindWords.current; val mark = findMark()
        val shown = remember(drawn, find, mark) { markMatches(AnnotatedString(drawn), find, mark) }
        val beside = with(LocalDensity.current) { 38.dp.toPx() } // Copy takes 52 dp of the row, the header form only its 14 at the end
        // A line or two that fit beside Copy need no header.
        val short = !headed && drawn.count { it == '\n' } < 2 && remember(sample, room, style) { measurer.measure(sample, style, softWrap = false).size.width <= room - beside }
        if (short) Row(Modifier.fillMaxWidth().background(T.codeBg, RoundedCornerShape(14.dp)).border(1.dp, T.lineSoft, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(shown, style = style, softWrap = false, modifier = Modifier.weight(1f).padding(vertical = 8.dp).testTag("codeText"))
            DisableSelection { IconTap(onClick = { copy(code) }, label = "Copy code", size = 48.dp) { CopyIcon(16.dp) } }
        } else Column(Modifier.fillMaxWidth().background(T.codeBg, RoundedCornerShape(14.dp)).border(1.dp, T.lineSoft, RoundedCornerShape(14.dp))) {
            DisableSelection {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(lang.orEmpty(), color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (wide) Text("Wrap", color = if (wrap) T.gold else T.text3, fontFamily = Inter, fontSize = 13.sp, fontWeight = if (wrap) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                            .toggleable(wrap, role = androidx.compose.ui.semantics.Role.Switch) { setWrap(it) }
                            .wrapContentHeight().padding(horizontal = 10.dp).testTag("wrapCode"))
                    IconTap(onClick = { copy(code) }, label = "Copy code", size = 48.dp) { CopyIcon(16.dp) }
                }
            }
            // Wrapped, a line that goes on is set in a little, so it can't be mistaken for a new one.
            if (wrap && wide) Text(shown, style = style.copy(textIndent = androidx.compose.ui.text.style.TextIndent(restLine = 1.5.em)), softWrap = true,
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp).testTag("codeWrapped"))
            else Box(Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                Text(shown, style = style, softWrap = false, modifier = Modifier.testTag("codeText"))
            }
        }
    }
}

private val cellText get() = body.copy(fontSize = 14.5.sp, lineHeight = 20.sp)
private val headText get() = cellText.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = T.text3)

/** What a cell's width is measured by. */
private data class Cell(val text: String, val head: Boolean, val end: Boolean, val pages: Pages)

/** The columns of a table: how wide each is, and whether it stands at the end. The same for every row, so they line up. */
@androidx.compose.runtime.Immutable
private data class Columns(val widths: List<Dp>, val ends: List<Boolean>)

/** A row of a table, under a line if it isn't the first. By itself: only a row that changed is drawn again while the table comes in. */
@Composable
private fun TableRow(row: List<String>, head: Boolean, columns: Columns, ctx: Ctx) {
    val style = if (head) headText else cellText
    Column(Modifier.graphicsLayer()) { // a layer of its own, as every block
        if (!head) Box(Modifier.width(columns.widths.fold(0.dp) { a, w -> a + w }).height(1.dp).background(T.lineSoft))
        Row(Modifier.background(if (head) T.surface else T.bg)) {
            row.forEachIndexed { c, text ->
                val end = columns.ends.getOrElse(c) { false }
                // One width per column for every row, so columns line up.
                Box(Modifier.width(columns.widths[c]).padding(horizontal = 13.dp, vertical = 10.dp), contentAlignment = if (end) Alignment.TopEnd else Alignment.TopStart) {
                    Rich(text, cellStyle(style, end), ctx, align = if (end) TextAlign.End else TextAlign.Start)
                }
            }
        }
    }
}

@Composable
private fun TableBlock(t: MdBlock.Table, ctx: Ctx, place: Int) {
    val cell = cellText
    val headStyle = headText
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val all = remember(t) { listOf(t.header) + t.rows }
    val reading = remember { TableReading() }
    val ends = remember(t) { reading.ends(t) }
    // How wide each cell's text is, for the same letters: a table that comes in is measured once, not again with each word.
    val pages = remember(all) { all.take(60).firstNotNullOfOrNull { r -> r.firstOrNull { '/' in it } }.orEmpty() }.let(ctx::pagesFor)
    val measured = remember(measurer, density, ctx) { HashMap<Cell, Int>() }
    // In a chat's turn the chat opens it, so it outlasts the turn moving into the history; elsewhere it is the table's own.
    val chats = LocalOpenTable.current; val turns = LocalCodeWraps.current
    var exploring by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = maxWidth
        val (columns, wide) = remember(t, room, density, pages) {
            with(density) {
                // As wide as the longest cell, but a long sentence wraps instead of pushing the rest off screen.
                val cap = (room.toPx() * 0.62f).coerceAtLeast(120.dp.toPx())
                val pad = 26.dp.toPx() + 2f
                val natural = t.header.indices.map { c ->
                    val end = ends[c]
                    all.take(60).maxOf { r -> // its widest line
                        val head = r === t.header; val text = r.getOrElse(c) { "" }
                        val known = ctx.pagesFor(text)
                        measured.getOrPut(Cell(text, head, end, known)) { measurer.measure(inline(text, known), cellStyle(if (head) headStyle else cell, end), softWrap = false).size.width }
                    }.toFloat().coerceIn(28.dp.toPx(), cap) + pad
                }.toMutableList()
                // A small table that only just doesn't fit (large text): let its widest text column wrap.
                val over = natural.sum() - room.toPx()
                if (over > 0 && natural.size <= 3) {
                    val widest = natural.indices.filter { !ends[it] }.maxByOrNull { natural[it] }
                    if (widest != null && natural[widest] - over >= room.toPx() * 0.3f) natural[widest] -= over
                }
                val spare = room.toPx() - natural.sum()
                // Spare room goes to the first column, so numbers sit at the right edge.
                Columns(natural.mapIndexed { c, w -> (if (c == 0 && spare > 0) w + spare else w).toDp() }, ends) to (spare < -1f)
            }
        }
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().border(1.dp, T.lineCard, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp)).semantics { contentDescription = "Table" }.horizontalScroll(rememberScrollState())) {
                all.forEachIndexed { r, row -> TableRow(row, head = r == 0, columns, ctx) }
            }
            // #117: only a table wider than the screen offers Explore: the whole table full screen, to sort, filter and read by row.
            if (wide) DisableSelection {
                Text("Explore", color = T.text2, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Explore the table") {
                            val turn = turns?.turn // as it is called now: its task may have ended since this was drawn
                            if (chats != null && turn != null && place >= 0) chats.open(turn, place) else exploring = true
                        }
                        .wrapContentHeight().padding(horizontal = 10.dp).testTag("exploreTable"))
            }
        }
    }
    // Not part of the reply's selection: it is a window of its own, and a long press in it would end the app.
    if (exploring) DisableSelection { TableExplorer(t, ctx) { exploring = false } }
}

private fun cellStyle(s: TextStyle, end: Boolean) = if (end) s.copy(fontFeatureSettings = "tnum") else s

private const val PILL = "site"
private const val CODE = "code"
private const val PILL_SIZE = 0.81f
private val linkSpan get() = SpanStyle(color = T.text, textDecoration = TextDecoration.Underline)
private val pillSpan get() = SpanStyle(color = T.text2, fontSize = PILL_SIZE.em, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.None)

fun inline(text: String, pages: Pages = Pages.None, complete: Boolean = true, open: (WebAddress) -> Unit = {}): AnnotatedString =
    drawnOf(InlineParser.parse(text, pages, complete), open)

private fun drawnOf(read: List<Inline>, open: (WebAddress) -> Unit): AnnotatedString = buildAnnotatedString { appendInline(read, open) }

/** Shown as the site alone: the text was the address, or a label that only names the site. */
private fun labelOnly(n: Inline.Link) = n.auto || n.address.isNamedBy(InlineParser.plain(n.children))

// Characters that turn the writing direction: with one before a link, its site would read backwards. Arabic and Hebrew need none.
private val turning = Regex("[\u202A-\u202E\u2066-\u2069]")

private fun AnnotatedString.Builder.appendInline(nodes: List<Inline>, open: (WebAddress) -> Unit) {
    for ((i, n) in nodes.withIndex()) when (n) {
        // "([site](…))": the label is a pill of its own, so the brackets around it go.
        is Inline.Text -> append(n.text.let { t -> if (t.startsWith(')') && bracketed(nodes, i - 1)) t.drop(1) else t }.let { t -> if (t.endsWith('(') && bracketed(nodes, i + 1)) t.dropLast(1) else t }.replace(turning, ""))
        Inline.Break -> append('\n')
        is Inline.Code -> { pushStringAnnotation(CODE, ""); withStyle(SpanStyle(fontFamily = Mono, fontSize = 13.5.sp, background = T.surface3, color = T.text)) { append(n.text.replace(turning, "")) }; pop() }
        is Inline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { appendInline(n.children, open) }
        is Inline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendInline(n.children, open) }
        is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendInline(n.children, open) }
        is Inline.Link -> appendLink(n, open)
    }
}

private fun bracketed(nodes: List<Inline>, link: Int): Boolean {
    val l = nodes.getOrNull(link) as? Inline.Link ?: return false
    return labelOnly(l) && (nodes.getOrNull(link - 1) as? Inline.Text)?.text?.endsWith('(') == true && (nodes.getOrNull(link + 1) as? Inline.Text)?.text?.startsWith(')') == true
}

/**
 * The site actually opened is always shown, taken from the parsed address and never from the agent's words: a
 * label that says something else stays, followed by the true site.
 */
private fun AnnotatedString.Builder.appendLink(n: Inline.Link, open: (WebAddress) -> Unit) {
    val site = n.address.site
    val label = WebAddress.plain(InlineParser.plain(n.children), 600)
    val link = LinkAnnotation.Clickable("link", TextLinkStyles()) { open(n.address) }
    withLink(link) {
        if (!labelOnly(n)) { withStyle(linkSpan) { append(label) }; append(' ') }
        pushStringAnnotation(PILL, site)
        // Non-breaking spaces as padding inside the pill; the site itself may wrap if it must.
        withStyle(pillSpan) { append("\u00A0\u00A0${WebAddress.shortSite(site)}\u00A0\u00A0") }
        pop()
    }
}
