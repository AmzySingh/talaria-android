package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.api.ProposedChange
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

// What an approval asks for: the exact command, or the file change Hermes sent with it, in colour.

/** What is decided on, and what [place] is told about: its end has to have been on screen before an Allow works. */
@Composable
internal fun Proposed(p: Prompt, place: InView) {
    val c = p.change ?: return CommandBox(p, place)
    if (c.partial) Warning("The middle of this change is missing: it was too long for Hermes to send whole. " +
        "Allow covers all of it, also what isn't shown.", "changeCut")
    if (c.files.several) Warning("One request, several files. Allow changes all of them.", "changeSeveral")
    if (c.loose) Warning("Lines without + or − can change too.", "changeLoose")
    ChangedFiles(c)
    if (c.hidden) HiddenInCommand("change")
    ChangeBox(c, place)
    if (p.command.isNotBlank()) AsText(p)
}

/** "Local wants to …". */
internal fun wants(p: Prompt) = when (p.change?.files?.several) {
    false -> "wants to change a file"
    true -> "wants to change files"
    null -> "wants to run this"
}

@Composable
private fun Warning(words: String, tag: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    StrokeIcon(Ico.alert, T.amber, 16.dp, Modifier.padding(top = 2.dp))
    Text(words, style = cardBody.copy(color = T.text), modifier = Modifier.weight(1f).testTag(tag))
}

/** Which files, as Hermes says it, never as the change's own text does. Nothing is shortened: the end of a long name may be what matters. */
@Composable
private fun ChangedFiles(c: ProposedChange) {
    val names = @Composable { m: Modifier ->
        Column(m) {
            Text(onOneLine(c.files.names), color = T.text, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 19.5.sp,
                fontWeight = FontWeight.SemiBold, style = LEFT_TO_RIGHT, modifier = Modifier.testTag("changeFile"))
            c.files.folder?.let {
                Text(buildAnnotatedString { append("in "); append(onOneLine(it)) }, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp,
                    lineHeight = 17.5.sp, style = LEFT_TO_RIGHT, modifier = Modifier.testTag("changeFolder"))
            }
        }
    }
    val counts = c.counts
    if (counts == null) return names(Modifier.fillMaxWidth())
    val (added, removed) = counts
    val said = "+$added −$removed"
    val shown = @Composable {
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = T.ok)) { append("+$added") }
            append(' ')
            withStyle(SpanStyle(color = T.fail)) { append("−$removed") }
        }, fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 19.5.sp, softWrap = false, maxLines = 1,
            modifier = Modifier.semantics { contentDescription = countWords(added, removed) }.testTag("changeCounts"))
    }
    // With large text long numbers would leave the name no room.
    if (LocalDensity.current.fontScale * said.length > 14f) Column(Modifier.fillMaxWidth()) { names(Modifier.fillMaxWidth()); shown() }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { names(Modifier.weight(1f)); shown() }
}

private val LEFT_TO_RIGHT = TextStyle(textDirection = TextDirection.Ltr)

/** A line of its own could pass for Talaria's words. */
private fun onOneLine(s: String): AnnotatedString = withMarks(asInACommand(s).replace("\n", "⟨U+000A⟩").replace("\t", "⟨U+0009⟩"), s)

/** The lines, with + and − and on a tint; only for reading. Never markdown, never a link. */
@Composable
private fun ChangeBox(c: ProposedChange, place: InView) {
    val density = LocalDensity.current; val fonts = LocalFontFamilyResolver.current; val palette = T.palette
    val pieces = remember(c) { ChangePiece.of(c.lines) }
    // Its own measurer without a memory: it is used beside the frame too.
    val laid = remember(pieces, palette, density, fonts) {
        ChangeLayout(pieces, palette, TextMeasurer(fonts, density, LayoutDirection.Ltr, cacheSize = 0), density)
    }
    LaunchedEffect(laid) {
        snapshotFlow { laid.now }.collectLatest { now ->
            if (now != null && !now.whole) laid.show(withContext(Dispatchers.Default) { laid.all(now.width) { ensureActive() } })
        }
    }
    val now = laid.now
    // Not all laid out yet: its end is somewhere below, so no Allow works. Deny does.
    SideEffect { if (now?.whole != true) place.endUnknown(now != null) }
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).clip(T.code)
        .semantics { isTraversalGroup = true }.testTag("change")) {
        Layout(
            content = {
                pieces.forEachIndexed { i, piece ->
                    Spacer(Modifier.semantics { text = AnnotatedString(piece.spoken) }
                        .drawBehind { laid.now?.pieces?.getOrNull(i)?.draw(this, laid) }.testTag("changeLines"))
                }
                if (now?.whole == true) Spacer(Modifier.endOf(place).testTag("changeEnd"))
            },
            modifier = Modifier.padding(horizontal = 1.dp, vertical = 8.dp).fillMaxWidth()
                .onGloballyPositioned {
                    place.changeAt = it.positionInWindow().y; place.change = laid.now
                    // Laid out anew in this very frame (the phone was turned): where its end was before says nothing now.
                    if (laid.now?.whole != true) place.endUnknown()
                },
        ) { parts, room ->
            val l = laid.at(room.maxWidth)
            val end = parts.getOrNull(pieces.size)?.takeIf { l.whole }?.measure(sized(l.width, l.lastRow))
            val placed = l.pieces.mapIndexed { i, piece -> parts[i].measure(sized(l.width, piece.height)) }
            layout(l.width, l.height) {
                placed.forEachIndexed { i, it -> it.place(0, l.pieces[i].top) }
                end?.place(0, l.height - l.lastRow)
            }
        }
    }
}

/** (A very long piece is higher than Compose can ask for. It is drawn whole all the same.) */
private fun sized(width: Int, height: Int) = Constraints.fitPrioritizingWidth(width, width, height, height)

/** What Hermes sent for its own screens, exactly, with its Copy. */
@Composable
private fun AsText(p: Prompt) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { open = !open }
        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.testTag("changeAsText"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StrokeIcon(if (open) Ico.chevronUp else Ico.chevronDown, T.text2, 13.dp)
        Text("What Hermes sent, as text", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
    }
    if (open) CommandBox(p, null)
}
