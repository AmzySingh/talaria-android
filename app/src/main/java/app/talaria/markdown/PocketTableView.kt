package app.talaria.markdown

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.talaria.markdown.PocketTable.Dir
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.Ico
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/**
 * The table of a chat's turn that is read full screen, kept by the chat and not by the row it was opened from: a reply that ends
 * gets another row, with its history. The [turn] by its key (or its task's) and the table's place in the reply's words.
 */
class OpenTable internal constructor(at: Pair<String, Int>?) {
    internal var at by mutableStateOf(at)
    val turn: String? get() = at?.first
    /** As last shown, and whether its reply was whole by then. Null: not shown yet (the chat is still being loaded). */
    internal var seen: Pair<MdBlock.Table, Boolean>? = null
    internal fun open(turn: String, place: Int) { seen = null; at = turn to place }
    internal fun close() { seen = null; at = null }
}
val LocalOpenTable = androidx.compose.runtime.compositionLocalOf<OpenTable?> { null }

@Composable
fun rememberOpenTable(): OpenTable = rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver({ o -> o.at?.let { listOf(it.first, it.second) }.orEmpty() }, { l -> OpenTable(if (l.isEmpty()) null else l[0] as String to l[1] as Int) })) { OpenTable(null) }

/** [open], full screen. [turn]: the key of the turn that has it by now, and [text] its reply's words as they are shown; null: there is no such turn. [whole]: those are all its words. It closes once that table isn't there any more. */
@Composable
fun FullScreenTable(open: OpenTable, turn: String?, text: String?, pages: app.talaria.links.Pages, complete: Boolean, whole: Boolean, onCopied: () -> Unit) {
    val place = open.at?.second ?: return
    val t = remember(text, place) { text?.let { tablesOf(MarkdownParser.parse(it)).getOrNull(place) } }
    val same = t != null && turn != null && open.seen.let { s -> if (s == null) turn == open.turn else t.continues(s.first, whole = s.second) }
    androidx.compose.runtime.SideEffect { if (same) { open.at = turn to place; open.seen = t to whole } else if (open.seen != null || turn != null && turn != open.turn) open.close() }
    if (!same) return
    val link = rememberOpenLink(); val copied by androidx.compose.runtime.rememberUpdatedState(onCopied)
    TableExplorer(t, remember(pages, complete, link) { Ctx(pages, complete, link) { copied() } }, open::close)
}

/** Whether it is [before], or, if that wasn't [whole] yet, what has become of it: its last line may have been cut short. */
private fun MdBlock.Table.continues(before: MdBlock.Table, whole: Boolean): Boolean =
    header == before.header && if (whole) rows == before.rows else before.rows.dropLast(1).let { rows.size >= it.size && rows.subList(0, it.size) == it }

/**
 * #117 Pocket tables: a table too wide for the screen, full screen. Tap a heading to sort, type to filter, tap a row for
 * its record (swipe between records). Read only: nothing here sends, asks or runs anything, and no cell is an action;
 * in the table a tap anywhere on a row opens its record. Every heading and value is shown exactly as written.
 */
@Composable
internal fun TableExplorer(t: MdBlock.Table, ctx: Ctx, onClose: () -> Unit) {
    if (LocalLocked.current) return
    app.talaria.ui.common.CoversTheChat() // its own window over the chat: a waiting send is taken back, approvals wait after it
    var query by rememberSaveable { mutableStateOf("") }
    var sortCol by rememberSaveable { mutableStateOf(-1) }
    var dir by rememberSaveable { mutableStateOf<Dir?>(null) }
    var record by rememberSaveable { mutableStateOf<Int?>(null) } // a place in [shown]: the record open, or last swiped to
    var opened by rememberSaveable { mutableStateOf(-1) } // where the record was opened from
    var returnTo by rememberSaveable { mutableStateOf<Int?>(null) } // a record swiped away from where it was opened: its row
    // Worked out once per table, not for every cell drawn: which columns are numbers, and every cell's words for the filter.
    val ends = remember(t) { t.header.indices.map(t::alignEnd) }
    val plains = remember(t) { PocketTable.plains(t) }
    val shown = remember(t, query, sortCol, dir) { PocketTable.sorted(t, PocketTable.matching(t, query, plains), sortCol, dir, plains) }
    // Kept here, not in the table, so coming back from a record finds the table where it was (down and sideways).
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val h = rememberScrollState()
    Dialog({ val r = record; if (r != null) { if (r != opened) returnTo = r; record = null } else onClose() }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current; val light = T.palette.light
        LaunchedEffect(light) { (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } } }
        // Its own window: tags are given to the emulator checks here too (#125).
        Column(Modifier.fillMaxSize().background(T.bg).semantics { testTagsAsResourceId = app.talaria.BuildConfig.ALLOW_LOCAL_HTTP }.systemBarsPadding()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).imePadding()) {
            val at = record?.takeIf { shown.isNotEmpty() }?.coerceIn(0, shown.lastIndex)
            if (at == null) {
                Grid(t, ctx, ends, shown, query, { query = it }, sortCol, dir, list, h, onSort = { c -> dir = if (c == sortCol) PocketTable.next(dir) else Dir.Up; sortCol = c }, onRow = { opened = it; record = it }, onClose = onClose)
                LaunchedEffect(Unit) { returnTo?.let { list.scrollToItem(it.coerceIn(0, maxOf(0, shown.lastIndex))) }; returnTo = null }
            } else Records(t, ctx, ends, shown, at, onPage = { record = it }, onBack = { if (at != opened) returnTo = at; record = null })
        }
    }
}

private val cellStyle @Composable get() = body.copy(fontSize = 14.5.sp, lineHeight = 20.sp) // the chat's own
private val headStyle @Composable get() = cellStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = T.text3)

/** The cell's words styled as in the chat, its links shown but not tappable: in the table, a tap is the row's. */
private fun noLinks(s: AnnotatedString) = AnnotatedString(s.text, s.spanStyles, s.paragraphStyles)

@Composable
private fun Grid(
    t: MdBlock.Table, ctx: Ctx, ends: List<Boolean>, shown: List<Int>, query: String, setQuery: (String) -> Unit, sortCol: Int, dir: Dir?,
    list: androidx.compose.foundation.lazy.LazyListState, h: ScrollState, onSort: (Int) -> Unit, onRow: (Int) -> Unit, onClose: () -> Unit,
) = Column(Modifier.fillMaxSize().testTag("tableExplorer")) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val n = t.rows.size
        val cols = t.header.size
        Text(if (shown.size == n) "$n row${if (n == 1) "" else "s"} · $cols column${if (cols == 1) "" else "s"}" else "${shown.size} of $n rows", color = T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.weight(1f))
        PillButton("Done", onClose, filled = true, height = 48.dp, modifier = Modifier.testTag("exploreDone"))
    }
    Text("Tap a heading to sort, a row to read it.", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
    // A few rows are seen at a glance: nothing to filter.
    if (t.rows.size >= FILTER_FROM) Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).fillMaxWidth().heightIn(min = 48.dp).border(1.dp, T.lineCard, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        StrokeIcon(Ico.search, T.text3, 18.dp)
        Box(Modifier.weight(1f).padding(start = 10.dp)) {
            if (query.isEmpty()) Text("Filter rows", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp)
            BasicTextField(query, setQuery, singleLine = true, textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                modifier = Modifier.fillMaxWidth().testTag("tableFilter").semantics { contentDescription = "Filter rows" })
        }
        if (query.isNotEmpty()) IconTap({ setQuery("") }, "Clear filter", size = 40.dp) { StrokeIcon(Ico.cross, T.text3, 16.dp) }
    }
    val widths = columnWidths(t, ctx)
    // The first column stays put, so a row is always known by its name; the rest scroll sideways together.
    Box(Modifier.weight(1f).fillMaxWidth().border(1.dp, T.lineCard, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)).clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))) {
        Column(Modifier.fillMaxSize()) {
            Line(t.header.indices.toList(), widths, h, Modifier.background(T.surface)) { c, w ->
                val arrow = if (c == sortCol) when (dir) { Dir.Up -> " ↑"; Dir.Down -> " ↓"; null -> "" } else ""
                val end = ends.getOrElse(c) { false }
                Box(Modifier.width(w).heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Sort") { onSort(c) }
                    .semantics { heading(); if (arrow.isNotEmpty()) stateDescription = if (dir == Dir.Up) "Sorted up" else "Sorted down" }
                    .padding(horizontal = 13.dp, vertical = 10.dp).testTag("sort-$c"), contentAlignment = if (end) Alignment.CenterEnd else Alignment.CenterStart) {
                    Text(noLinks(inline(t.header[c], ctx.pages)) + AnnotatedString(arrow), style = headStyle.copy(color = if (arrow.isEmpty()) T.text3 else T.text), textAlign = if (end) TextAlign.End else TextAlign.Start)
                }
            }
            if (shown.isEmpty() && query.isNotBlank()) Text("No rows hold “${query.trim()}”.", color = T.text3, fontFamily = Inter, fontSize = 14.5.sp, modifier = Modifier.padding(16.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ptRows"), state = list) {
                items(shown, key = { it }) { r ->
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
                    val row = t.rows[r]
                    Line(t.header.indices.toList(), widths, h, Modifier.clickable(onClickLabel = "Open row") { onRow(shown.indexOf(r)) }.testTag("ptRow-$r")) { c, w ->
                        val end = ends.getOrElse(c) { false }
                        Box(Modifier.width(w).padding(horizontal = 13.dp, vertical = 10.dp), contentAlignment = if (end) Alignment.TopEnd else Alignment.TopStart) {
                            Text(noLinks(inline(row.getOrElse(c) { "" }, ctx.pages)), style = if (end) cellStyle.copy(fontFeatureSettings = "tnum") else cellStyle, textAlign = if (end) TextAlign.End else TextAlign.Start)
                        }
                    }
                }
            }
        }
        // More columns to the right: they fade out at the edge until the last one is reached. Only drawn: a touch goes to what is under it.
        if (h.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(70.dp).fillMaxHeight().background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(T.bg.copy(alpha = 0f), T.bg))).testTag("tableFade"))
    }
}

/** From this many rows on, the full-screen table can be filtered. */
private const val FILTER_FROM = 8

/** One line of the table: its first cell kept in place, the others scrolled by [h], shared by every line. */
@Composable
private fun Line(cols: List<Int>, widths: List<Dp>, h: ScrollState, modifier: Modifier, cell: @Composable (Int, Dp) -> Unit) =
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp)) {
        cols.firstOrNull()?.let { cell(it, widths[it]) }
        if (cols.size > 1) Row(Modifier.weight(1f).horizontalScroll(h)) { cols.drop(1).forEach { cell(it, widths[it]) } }
    }

/** A width per column: as wide as its longest cell, within reason; a long one wraps. The first, kept in place, at most 40%. */
@Composable
private fun columnWidths(t: MdBlock.Table, ctx: Ctx): List<Dp> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val room = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    val cell = cellStyle; val head = headStyle
    return remember(t, room, density, cell) {
        with(density) {
            t.header.indices.map { c ->
                val natural = (listOf(t.header) + t.rows.take(200)).maxOf { r -> measurer.measure(noLinks(inline(r.getOrElse(c) { "" }, ctx.pages)), if (r === t.header) head else cell, softWrap = false).size.width }.toDp()
                val cap = if (c == 0) room * 0.4f else 260.dp
                natural.coerceIn(36.dp, cap) + 26.dp + (if (c == 0) 0.dp else 14.dp) // room for the sort arrow
            }
        }
    }
}

/** One row at a time as a record: each heading, quiet, above its value. Swipe, or the arrows, for the next. */
@Composable
private fun Records(t: MdBlock.Table, ctx: Ctx, ends: List<Boolean>, shown: List<Int>, start: Int, onPage: (Int) -> Unit, onBack: () -> Unit) = Column(Modifier.fillMaxSize().testTag("record")) {
    val pager = rememberPagerState(initialPage = start) { shown.size }
    val page by androidx.compose.runtime.rememberUpdatedState(onPage)
    LaunchedEffect(pager) { androidx.compose.runtime.snapshotFlow { pager.currentPage }.collect { page(it) } } // the table comes back to it
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton("Table", onBack, height = 48.dp, modifier = Modifier.testTag("recordBack").semantics { contentDescription = "Back to the table" })
        Text("${pager.currentPage + 1} of ${shown.size}", color = T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(start = 14.dp).testTag("recordCount"))
        IconTap({ scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, "Previous row", enabled = pager.currentPage > 0, modifier = Modifier.testTag("recordPrev")) {
            StrokeIcon(Ico.back, if (pager.currentPage > 0) T.text else T.text3, 20.dp)
        }
        IconTap({ scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, "Next row", enabled = pager.currentPage < shown.lastIndex, modifier = Modifier.testTag("recordNext")) {
            StrokeIcon(Ico.back, if (pager.currentPage < shown.lastIndex) T.text else T.text3, 20.dp, Modifier.graphicsLayer { scaleX = -1f })
        }
    }
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().testTag("recordPager"), key = { shown[it] }) { page ->
        val r = shown[page]
        val row = t.rows[r]
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp).testTag("record-$r"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            t.header.indices.forEach { c ->
                if (c > 0) Box(Modifier.padding(vertical = 12.dp).fillMaxWidth().height(1.dp).background(T.lineSoft))
                Text(noLinks(inline(t.header[c], ctx.pages)), style = headStyle, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(2.dp))
                Rich(row.getOrElse(c) { "" }, cellStyle.copy(fontSize = 16.sp, lineHeight = 23.sp, fontFeatureSettings = if (ends.getOrElse(c) { false }) "tnum" else null), ctx)
            }
        }
    }
}
