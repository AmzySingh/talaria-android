package app.talaria.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.history.Diff
import app.talaria.history.FileChange
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T

private fun totals(changes: List<FileChange>): Pair<Int, Int>? =
    if (changes.all { it.added != null && it.removed != null }) changes.sumOf { it.added!! } to changes.sumOf { it.removed!! } else null

private fun files(n: Int) = if (n == 1) "1 file" else "$n files"
private fun lines(n: Int) = if (n == 1) "1 line" else "$n lines"
/** "12 lines added, 1 removed", as read out. */
internal fun countWords(added: Int, removed: Int) = "${lines(added)} added, $removed removed"

/** #109: under a reply whose task recorded file changes. Named for what it is: shell commands can change files too. */
@Composable
fun ChangesPill(changes: List<FileChange>, onClick: () -> Unit) {
    val counts = totals(changes)
    val said = "Recorded changes, ${files(changes.size)}" + (counts?.let { (a, r) -> ", " + countWords(a, r) } ?: "")
    Column(
        Modifier.testTag("changes").heightIn(min = 48.dp).clip(T.row).border(1.dp, T.lineStrong, T.row).clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = said }.padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            StrokeIcon(Ico.edit, T.text3, 15.dp)
            Text("Recorded changes · ${files(changes.size)}", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, fill = false))
        }
        counts?.let { (a, r) ->
            // A line of their own: measuring a count into the label's remaining width can clip even a short number.
            val addedColor = T.ok; val removedColor = T.fail
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = addedColor)) { append("+$a") }
                append(" ")
                withStyle(SpanStyle(color = removedColor)) { append("−$r") }
            }, fontFamily = Mono, fontSize = 12.5.sp, softWrap = false, maxLines = 1, modifier = Modifier.padding(start = 22.dp))
        }
    }
}

@Composable
private fun Counts(added: Int, removed: Int) {
    Text("+$added", color = T.ok, fontFamily = Mono, fontSize = 12.5.sp)
    Text("−$removed", color = T.fail, fontFamily = Mono, fontSize = 12.5.sp)
}

/** Each file once, with what happened to it; a tap opens its diff (and the linter's words) in the step viewer. Everything here is the agent's text, shown as plain text. */
@Composable
fun ChangesSheet(changes: List<FileChange>, onOpen: (FileChange) -> Unit, onDismiss: () -> Unit, state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState()) {
    Sheet(onDismiss) {
        Text("Recorded changes", color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        Text("What the agent's file-editing tool recorded in this task. Commands it ran can change files too, and those aren't listed.",
            color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 10.dp))
        // Lazily: a task can touch hundreds of files.
        LazyColumn(Modifier.heightIn(max = 600.dp).testTag("changeList"), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(changes, key = { i, c -> "$i ${c.path}" }) { _, c -> // two rows with one name must not stop the app
                val kind = when (c.kind) { FileChange.Kind.Created -> "New"; FileChange.Kind.Deleted -> "Deleted"; FileChange.Kind.Moved -> "Moved"; FileChange.Kind.Edited -> null }
                val opens = hasWords(c)
                Row(
                    Modifier.testTag("change").fillMaxWidth().heightIn(min = 48.dp).clip(T.row).border(1.dp, T.lineCard, T.row)
                        .clickable(enabled = opens, role = Role.Button, onClickLabel = "Show the changes") { onOpen(c) }
                        .semantics(mergeDescendants = true) {}.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.path.substringAfterLast('/').ifBlank { c.path }, color = T.text, fontFamily = Mono, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if ('/' in c.path) Text(c.path, color = T.text3, fontFamily = Mono, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (c.lint != null) Text("The linter found a problem", color = T.fail, fontFamily = Inter, fontSize = 12.5.sp)
                    }
                    kind?.let { Text(it, color = if (c.kind == FileChange.Kind.Deleted) T.fail else T.ok, fontFamily = Inter, fontSize = 12.5.sp, fontWeight = FontWeight.Medium) }
                    if (c.added != null && c.removed != null) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = countWords(c.added, c.removed) }, horizontalArrangement = Arrangement.spacedBy(7.dp)) { Counts(c.added, c.removed) }
                }
            }
        }
    }
}

/**
 * One file's changes in the step viewer (laid out in pieces, searched and coloured off the main thread): its diff, then the
 * linter's words. Colour comes from the diff alone and stops where the text stops being it. READ-16: [from] are the files of the
 * task, one step away each; those with nothing to show aren't counted. Copy gives the diff as it was recorded.
 */
@Composable
fun ChangeSheet(c: FileChange, agentName: String, onCopied: () -> Unit, onDismiss: () -> Unit, from: List<FileChange> = listOf(c), onGo: (FileChange) -> Unit = {}) {
    val lint = c.lint?.let { (if (c.diff.isBlank()) "" else "\n\n") + "The linter found a problem:\n$it" } ?: ""
    val (diff, marks) = remember(c) { Diff.reading(c.diff) }
    val files = remember(from) { from.filter(::hasWords) }
    val at = files.indexOfFirst { it === c }.let { if (it >= 0) it else files.indexOf(c) }
    StepOutputSheet(LogItem.Tool("change:${c.path}", "patch", c.path, StepStatus.Ok), diff + lint, null, agentName, onCopied, onDismiss,
        findLabel = "Find in this file", original = c.diff.trimEnd('\n') + lint, marks = marks) {
        // As a table's records: which one of how many, and the ones before and after it.
        if (files.size > 1 && at >= 0) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${at + 1} of ${files.size}", color = T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(start = 4.dp).testTag("fileCount").semantics { liveRegion = LiveRegionMode.Polite })
            IconTap({ onGo(files[at - 1]) }, "Previous file", enabled = at > 0, modifier = Modifier.testTag("filePrevious")) { StrokeIcon(Ico.back, if (at > 0) T.text else T.text3, 20.dp) }
            IconTap({ onGo(files[at + 1]) }, "Next file", enabled = at < files.lastIndex, modifier = Modifier.testTag("fileNext")) { StrokeIcon(Ico.chevronRight, if (at < files.lastIndex) T.text else T.text3, 20.dp) }
        }
    }
}

private fun hasWords(c: FileChange) = c.diff.isNotBlank() || c.lint != null
