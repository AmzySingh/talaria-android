package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.chat.CommandLines
import app.talaria.chat.Hidden
import app.talaria.ui.common.CopyIcon
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T

// An approval's exact command and what is said about it: whatever can't be seen in them is shown.

/** What the agent says about the command: what can't be seen in it, and is part of no word, is shown as in the command. */
internal fun described(p: Prompt) = p.description.replace("\r\n", "\n").let { d -> withMarks(Hidden.marked(d, command = false), d) }

/** A line of what is decided on, as it is shown: what can't be seen as its number, from left to right. */
internal fun asInACommand(line: String) = Hidden.inOrder(Hidden.marked(line))

/** [shown] with its marks in bold red, if it is another text than [real]: marks the agent wrote itself aren't marks. */
internal fun withMarks(shown: String, real: String) = buildAnnotatedString {
    append(shown)
    if (shown != real) Hidden.mark.findAll(shown).forEach { m -> addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = T.fail), m.range.first, m.range.last + 1) }
}

/** The exact command, a piece per line. A long one-liner a piece per line, risky words in bold; only for reading: Copy gives the command exactly.
 * No [place]: something else is decided on (a file change), and this is there to compare. */
@Composable
internal fun CommandBox(p: Prompt, place: InView?) {
    if (p.command.isBlank()) return Text("The agent didn't send a command.", style = cardBody.copy(color = T.fail), modifier = (if (place == null) Modifier else Modifier.endOf(place)).testTag("noCommand"))
    val toaster = LocalToaster.current
    val copy = rememberGuardedCopy { toaster.copied() }
    if (Hidden.marked(p.command) != p.command) HiddenInCommand()
    // Named for a screen reader, so where the explanation ends and the command begins is said (#115). Copy in the corner, beside
    // the text and never over it; it is still read after the command.
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).semantics { contentDescription = "Exact command"; isTraversalGroup = true }.testTag("command")) {
        CommandPieces(p.command, Modifier.padding(start = 12.dp, end = 48.dp, top = 10.dp, bottom = 10.dp), place)
        IconTap(onClick = { copy(p.command) }, label = "Copy the command", modifier = Modifier.align(Alignment.TopEnd).semantics { traversalIndex = 1f }.testTag("copyCommand")) { CopyIcon() }
    }
}

@Composable
internal fun HiddenInCommand(what: String = "command") = Text("This $what has hidden characters, shown here in ⟨ ⟩.", style = cardBody.copy(color = T.fail), modifier = Modifier.testTag("hiddenInCommand"))

internal fun commandPieces(marked: String) = CommandLines.split(marked) ?: listOf(marked)

/** [command] to read: characters that can't be seen could make it look like another one, so each is shown as its number. [maxLines]: only its start (a request that is over). */
@Composable
internal fun CommandPieces(command: String, modifier: Modifier, place: InView? = null, maxLines: Int = Int.MAX_VALUE, onCut: () -> Unit = {}) {
    val marked = remember(command) { Hidden.marked(command) }
    val lines = remember(marked, maxLines) { commandPieces(marked).take(maxLines) }
    val styled = remember(lines, T.palette) { lines.map(Hidden::inOrder).let { drawn ->
        val bold = CommandLines.risky(drawn)
        drawn.mapIndexed { n, line -> buildAnnotatedString {
            append(if (marked != command) withMarks(line, "") else AnnotatedString(line))
            bold[n].forEach { r -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), r.first, r.last + 1) }
        } }
    } }
    Column(modifier) {
        styled.forEachIndexed { n, line ->
            Text(
                line, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 19.sp, color = T.text, textDirection = TextDirection.Ltr),
                onTextLayout = { if (place != null) place.laid[n] = it; if (it.hasVisualOverflow) onCut() },
                modifier = Modifier.padding(start = if (n == 0) 0.dp else 14.dp).then(if (place == null) Modifier else Modifier.onGloballyPositioned { place.tops[n] = it.positionInWindow().y }.then(if (n == styled.lastIndex) Modifier.endOf(place) else Modifier)),
            )
        }
    }
}

/** The kind's name as Hermes sent it, with what can't be seen shown as in the command. On one line: a line of its own could pass for Talaria's words. */
internal fun kindOf(p: Prompt): AnnotatedString = p.description.replace(Regex("[\\r\\n\\t]+"), " ").trim(' ').let { d -> Hidden.marked(d).let { m -> withMarks(Hidden.inOrder(m), if (m == d) Hidden.inOrder(m) else "") } }
