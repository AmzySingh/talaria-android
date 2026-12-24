package app.talaria.ui.chat

// READ-3: what an open step shows: what was asked, whole and exactly, then what came back.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.Hidden
import app.talaria.history.Diff
import app.talaria.history.StepOutput
import app.talaria.run.LogItem
import app.talaria.run.verbFor
import app.talaria.ui.common.CopyIcon
import app.talaria.ui.common.IconTap
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T

/** The most of a command that is laid out inside the chat, in characters; all of a longer one is in the step's own sheet, a piece at a time. */
internal const val COMMAND_IN_ROW = 4_000

/** "make world + 3 commands": Hermes's own words after a live command's first part (`shell_plus_many`, in its language), not part of it. */
private val MORE = Regex(" \\+ \\d+ \\p{L}[\\p{L}() ]*$")

/** A live step has only the start of what was asked, and only a cut one is worth opening: a file's name is all on its row. */
private fun startOnly(t: LogItem.Tool) = t.call == null && !t.helper && t.label.isNotBlank() && t.label != t.tool && verbFor(t.tool).let { it != "Read" && it != "Edited" }

/** Whether there is anything to open a step for. Nothing is read whole to find out: this is asked for every row. */
internal fun opens(t: LogItem.Tool) = t.output.isNotBlank() || t.nothing || t.call?.blank == false || startOnly(t)

@Composable
internal fun StepBody(t: LogItem.Tool, onShowAll: () -> Unit) {
    val toaster = app.talaria.ui.common.LocalToaster.current
    val copy = rememberGuardedCopy { toaster.show("Copied") }
    val ran = verbFor(t.tool) == "Ran"
    val command = remember(t.call, t.label) { t.call?.whole ?: if (startOnly(t)) t.label.replace(MORE, "") else "" }
    Column(Modifier.padding(start = 25.dp, bottom = 8.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (command.isNotBlank()) {
            val shown = remember(command) { StepOutput.clip(command, COMMAND_IN_ROW) }
            if (t.call == null && ran) Quiet("Start of the command")
            HiddenNote(command, ran, shown)
            Column(Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    CommandText(shown, Modifier.padding(start = 12.dp, end = if (t.call != null) 48.dp else 12.dp, top = 10.dp, bottom = 10.dp).testTag("stepCommand"))
                    // Never of a start alone: pasted, it would be another command.
                    if (t.call != null) IconTap({ copy(command) }, copyLabel(ran), Modifier.align(Alignment.TopEnd).testTag("copyStepCommand")) { CopyIcon() }
                }
                if (shown.length < command.length) ShowAll(command.length, "showAllCommand", onShowAll)
            }
        }
        if (t.nothing) Quiet("It printed nothing.") else if (t.output.isNotBlank() && command.isNotBlank()) Quiet("Result")
        if (t.output.isNotBlank()) Column(Modifier.fillMaxWidth()) {
            Printed(t.output, T.text3, t.colours, t.fullLength.takeIf { t.fullKey != null }, 0, copy, onShowAll)
        }
    }
}

/** A thought's words, in a box as before: it has no command and no result. */
@Composable
internal fun ThoughtBody(text: String) {
    val toaster = app.talaria.ui.common.LocalToaster.current
    val copy = rememberGuardedCopy { toaster.show("Copied") }
    Column(Modifier.padding(start = 25.dp, bottom = 8.dp).fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code)) { Printed(text, T.text2, emptyList(), null, 12, copy) {} }
}

@Composable
private fun ColumnScope.Printed(text: String, color: Color, colours: List<Diff.Span>, fullLength: Int?, edge: Int, copy: (String) -> Unit, onShowAll: () -> Unit) {
    SelectionContainer {
        Text(if (colours.isEmpty()) AnnotatedString(text) else buildAnnotatedString { append(text); coloured(colours, 0, text.length) }, style = TextStyle(fontFamily = Mono, fontSize = 12.sp, lineHeight = 18.6.sp, color = color),
            maxLines = if (fullLength != null) 10 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = edge.dp, vertical = if (edge > 0) 10.dp else 0.dp))
    }
    if (fullLength != null) ShowAll(fullLength, "showAll", onShowAll, edge)
    else Text("Copy", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
        modifier = Modifier.clickable(role = Role.Button) { copy(text) }.heightIn(min = 48.dp).widthIn(min = 48.dp).wrapContentHeight().padding(horizontal = edge.dp).align(Alignment.Start))
}

@Composable
private fun ShowAll(length: Int, tag: String, onClick: () -> Unit, edge: Int = 12) = Text(
    "Show all · ${"%,d".format(length)} characters", color = T.gold, fontFamily = Inter, fontSize = 13.sp,
    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = edge.dp).testTag(tag),
)

@Composable
internal fun Quiet(words: String, modifier: Modifier = Modifier) = Text(words, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, modifier = modifier)

internal fun copyLabel(command: Boolean) = if (command) "Copy the command" else "Copy what was asked"

/** As on the approval card (#192): characters that can't be seen could make it look like another command, so each is shown as its number. */
@Composable
internal fun HiddenNote(text: String, command: Boolean, shown: String = text) {
    val here = remember(shown) { Hidden.marked(shown) != shown }
    if (here || remember(text) { Hidden.marked(text) != text }) Text("This ${if (command) "command " else ""}has hidden characters, " + (if (here) "shown here in ⟨ ⟩." else "further on: see Show all."), color = T.fail, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.testTag("hiddenInStep"))
}

/** [text] for reading, its own line breaks kept. It can't be selected: Copy beside it gives it exactly, without the marks. */
@Composable
internal fun CommandText(text: String, modifier: Modifier = Modifier) {
    val shown = remember(text, T.palette) {
        val marked = Hidden.marked(text)
        val lines = marked.split('\n').joinToString("\n", transform = Hidden::inOrder)
        buildAnnotatedString {
            append(lines)
            if (marked != text) Hidden.mark.findAll(lines).forEach { m -> addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = T.fail), m.range.first, m.range.last + 1) }
        }
    }
    Text(shown, style = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 19.sp, color = T.text, textDirection = TextDirection.Ltr), modifier = modifier)
}
