package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.FindInOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.talaria.chat.OutputSpot
import app.talaria.history.Diff
import app.talaria.history.StepOutput
import app.talaria.run.LogItem
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.MatchChevron
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T

/**
 * Everything a step printed, laid out piece by piece so a 100,000-character result stays smooth.
 * [cutFrom] is set when only the phone's shortened copy is available.
 * READ-3: first comes what was asked, whole. READ-14: [find] is in the find box from the start, so it opens on
 * the first line that has them. READ-16: [original] is what Copy gives when [text] was made easier to read, with [marks] as its colours.
 */
@Composable
fun StepOutputSheet(
    step: LogItem.Tool, text: String, cutFrom: Int?, agentName: String, onCopied: () -> Unit, onDismiss: () -> Unit, row: Pair<String, String>? = null,
    find: String = "", findLabel: String = "Find in this output", original: String? = null, marks: List<Diff.Span>? = null, above: @Composable () -> Unit = {},
) {
    val copy = rememberGuardedCopy(onCopied)
    val shown = remember(text) { StepOutput.clip(text, StepOutput.MAX_SHOWN) }
    val pieces = remember(shown) { StepOutput.pieces(shown) }
    val chunks = remember(pieces) { pieces.map { it.second } }
    val starts = remember(pieces) { IntArray(pieces.size) { pieces[it].first } }
    val command = remember(step.call) { StepOutput.clip(step.call?.whole.orEmpty(), StepOutput.MAX_SHOWN) }
    val asked = remember(command) { if (command.isBlank()) emptyList() else StepOutput.pieces(command).map { it.second } }
    val head = if (asked.isEmpty()) 0 else asked.size + 2 // the rows of the list before the output's own
    var words by remember { mutableStateOf(find) }
    // Off the main thread: there can be 200,000 characters. What was found goes with the words it was found for.
    var found by remember(shown) { mutableStateOf(Pair("", emptyList<OutputSpot>())) }
    LaunchedEffect(shown, words) { val q = words; val s = if (q.isBlank()) emptyList() else withContext(Dispatchers.Default) { FindInOutput.spots(shown, starts, q) }; found = q to s }
    val spots = found.second
    // A patch's added and removed lines, on the same text that is searched and copied; the + and - stay, so colour isn't all that says it.
    @android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // it does: lint doesn't see through withContext
    val diffSpans by produceState(emptyList<Diff.Span>(), shown, row) { value = emptyList(); value = row?.let { (tool, r) -> withContext(Dispatchers.Default) { Diff.spans(tool, r, shown) } }.orEmpty() }
    val colours = marks ?: diffSpans
    var at by remember(found) { mutableStateOf(0) }
    val list = remember(text) { androidx.compose.foundation.lazy.LazyListState() } // another file (READ-16): from its start
    LaunchedEffect(found, at) {
        val s = spots.getOrNull(at) ?: return@LaunchedEffect
        list.scrollToItem(head + s.chunk)
        // A piece can be taller than the screen: roughly to where in it the match is.
        val size = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == head + s.chunk }?.size ?: return@LaunchedEffect
        val down = (s.start - starts[s.chunk]).toFloat() / chunks[s.chunk].length.coerceAtLeast(1)
        if (size > list.layoutInfo.viewportSize.height / 2) list.scrollToItem(head + s.chunk, (down * size - list.layoutInfo.viewportSize.height / 3).toInt().coerceAtLeast(0))
    }
    val length = found.first.trim().length
    val note = when {
        cutFrom != null -> "Shortened: only the start is saved on this phone (${n(text.length)} of ${n(cutFrom)} characters). The rest loads when $agentName is reachable."
        shown.length < text.length -> "Shortened: the first ${n(shown.length)} of ${n(text.length)} characters. Copy takes the same part."
        else -> null
    }
    Sheet(onDismiss) {
        Column(Modifier.heightIn(max = 640.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${step.verb} ", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp)
                Text(step.label, style = TextStyle(fontFamily = Mono, fontSize = 13.sp, color = T.text), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                PillButton("Copy", { copy(original?.let { StepOutput.clip(it, StepOutput.MAX_SHOWN) } ?: shown) }, height = 48.dp, modifier = Modifier.padding(start = 10.dp).testTag("copyOutput"))
            }
            above()
            if (note != null) app.talaria.ui.common.Warning(note, Modifier.padding(bottom = 10.dp).testTag("shortened"))
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).background(T.surface2, T.pill).border(1.dp, T.lineSoft, T.pill).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(end = if (words.isEmpty()) 14.dp else 0.dp, top = 8.dp, bottom = 8.dp), contentAlignment = Alignment.CenterStart) {
                        if (words.isEmpty()) Text(findLabel, color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, maxLines = 1)
                        BasicTextField(words, { words = it }, singleLine = true, textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                            modifier = Modifier.fillMaxWidth().testTag("outputFind").semantics { contentDescription = findLabel })
                    }
                    if (words.isNotEmpty()) IconTap(onClick = { words = "" }, label = "Clear search", modifier = Modifier.testTag("clearOutputFind")) { StrokeIcon(Ico.cross, T.text3, 14.dp) }
                }
                IconTap(onClick = { at++ }, label = "Next match", enabled = found.first == words && at + 1 < spots.size, modifier = Modifier.testTag("outputNext")) { MatchChevron(up = false, enabled = found.first == words && at + 1 < spots.size) }
                IconTap(onClick = { at-- }, label = "Previous match", enabled = found.first == words && at > 0, modifier = Modifier.testTag("outputPrevious")) { MatchChevron(up = true, enabled = found.first == words && at > 0) }
            }
            if (words.isNotBlank() && found.first == words) Text(FindInOutput.words(spots.size, at, note != null), color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp).testTag("outputWords").semantics { liveRegion = LiveRegionMode.Polite })
            SelectionContainer(Modifier.weight(1f, fill = false)) {
                LazyColumn(
                    state = list, modifier = Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).testTag("stepOutput"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (asked.isNotEmpty()) {
                        val ran = app.talaria.run.verbFor(step.tool) == "Ran"
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { HiddenNote(command, ran) }
                                IconTap({ copy(step.call?.whole.orEmpty()) }, copyLabel(ran), Modifier.testTag("copySheetCommand")) { app.talaria.ui.common.CopyIcon() }
                            }
                        }
                        itemsIndexed(asked) { _, c -> androidx.compose.foundation.text.selection.DisableSelection { CommandText(c, Modifier.fillMaxWidth().testTag("sheetCommand")) } }
                        item { androidx.compose.foundation.text.selection.DisableSelection { if (step.nothing || text.isNotBlank()) Quiet(if (step.nothing) "It printed nothing." else "Result", Modifier.padding(top = 12.dp, bottom = 6.dp)) } }
                    }
                    itemsIndexed(chunks) { n, c -> Text(marked(c, starts[n], spots, at, length, colours), style = TextStyle(fontFamily = Mono, fontSize = 12.sp, lineHeight = 18.6.sp, color = T.text2), modifier = Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

/** One piece of the output with its matches marked, the current one stronger, and a patch's added and removed lines coloured. */
private fun marked(c: String, start: Int, spots: List<OutputSpot>, at: Int, length: Int, colours: List<Diff.Span> = emptyList()): AnnotatedString {
    if (spots.isEmpty() && colours.isEmpty()) return AnnotatedString(c)
    return buildAnnotatedString {
        append(c)
        coloured(colours, start, c.length)
        var i = spots.binarySearchBy(start - length + 1) { it.start }.let { if (it >= 0) it else -it - 1 }
        while (i < spots.size && spots[i].start < start + c.length) {
            val from = (spots[i].start - start).coerceAtLeast(0); val to = (spots[i].start + length - start).coerceAtMost(c.length)
            if (to > from) addStyle(SpanStyle(background = if (i == at) T.gold.copy(alpha = app.talaria.ui.theme.SELECTED) else T.goldTint, color = T.text, textDecoration = if (i == at) TextDecoration.Underline else null), from, to)
            i++
        }
    }
}

/** The colours of [colours] that fall within the piece from [start], [length] long. */
internal fun AnnotatedString.Builder.coloured(colours: List<Diff.Span>, start: Int, length: Int) {
    var i = colours.binarySearchBy(start) { it.to }.let { if (it >= 0) it else -it - 1 }
    while (i < colours.size && colours[i].from < start + length) {
        val from = (colours[i].from - start).coerceAtLeast(0); val to = (colours[i].to - start).coerceAtMost(length)
        if (to > from) addStyle(SpanStyle(color = if (colours[i].kind == Diff.Kind.Added) T.ok else T.fail), from, to)
        i++
    }
}

private fun n(i: Int) = "%,d".format(i)
