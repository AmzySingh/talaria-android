package app.talaria.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.markdown.InlineParser
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * READ-5: a finished task's log in chapters. What the agent said while it worked heads the steps that came after it, in its own
 * words; what came before its first words is under "Start". Nothing is moved, left out or made up.
 */
object Chapters {
    /** [title]: null for what has no heading (a thought before the first note). [id] keeps its open state with the steps' own. */
    data class Chapter(val id: String, val title: String?, val items: List<LogItem>) {
        val steps: Int get() = items.count { it is LogItem.Tool }
        val failed: Int get() = items.count { it is LogItem.Tool && it.status == StepStatus.Fail }
        /** "14 steps · 1 failed"; empty without a step. */
        val count: String get() = if (steps == 0) "" else "$steps ${if (steps == 1) "step" else "steps"}" + if (failed > 0) " · $failed failed" else ""
        /** What stays in sight under its closed heading: what failed, a request that ran out, and what the agent asked the owner (the saved history keeps that as a step). */
        val inSight: List<LogItem> get() = items.filter { it is LogItem.You || it is LogItem.Tool && (it.status != StepStatus.Ok || it.tool == "clarify") }
    }

    /** Null with fewer than two notes: the log is shown as it is. [cards]: answer cards are on, so one at the end of a note is words here too. */
    fun of(items: List<LogItem>, cards: Boolean = false): List<Chapter>? {
        val notes = items.indices.filter { (items[it] as? LogItem.Note)?.text?.isNotBlank() == true }
        if (notes.size < 2) return null
        val before = items.subList(0, notes[0])
        return listOfNotNull(before.takeIf { it.isNotEmpty() }?.let { Chapter("chapter:${it[0].id}", "Start".takeIf { _ -> before.any { i -> i !is LogItem.Thought } }, it) }) +
            notes.mapIndexed { k, at -> Chapter("chapter:${items[at].id}", InlineParser.plain(InlineParser.parse(app.talaria.history.AnswerCards.plain((items[at] as LogItem.Note).text, cards))).trim(), items.subList(at + 1, notes.getOrElse(k + 1) { items.size })) }
    }
}

/** The chapters, a thin line between them. [row] draws a step as the log always does. */
@Composable
internal fun ChapterRows(chapters: List<Chapters.Chapter>, isOpen: (String) -> Boolean, onToggle: (String) -> Unit, row: @Composable (Typeset.Line) -> Unit) = Column(Modifier.fillMaxWidth()) {
    chapters.forEachIndexed { i, c -> ChapterRow(c, i == 0, isOpen, onToggle, row) }
}

@Composable
internal fun ChapterRow(c: Chapters.Chapter, first: Boolean, isOpen: (String) -> Boolean, onToggle: (String) -> Unit, row: @Composable (Typeset.Line) -> Unit) = Column(Modifier.fillMaxWidth()) {
    val hold = LocalUnfolded.current // the heading tapped stays where it is
    val open = c.title == null || isOpen(c.id)
    if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
    if (c.title != null) Heading(c, open) { hold?.before?.invoke(true); onToggle(c.id) }
    Column(Modifier.padding(start = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        remember(c, open) { if (open) Typeset.lines(c.items) else c.inSight.map(Typeset::One) }.forEach { row(it) }
    }
}

@Composable
private fun Count(c: Chapters.Chapter) { if (c.count.isNotEmpty()) Text(c.count, color = T.text3, fontFamily = Inter, fontSize = 13.sp) }

@Composable
private fun Heading(c: Chapters.Chapter, open: Boolean, onToggle: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small)
        .then(if (c.items.isEmpty()) Modifier else Modifier.clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = if (open) "Expanded" else "Collapsed" })
        .semantics { heading() }.padding(vertical = 11.dp).testTag("chapter"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    // Said at length: its start while closed, all of it once open. Only words: what is written in it is no link here.
    val under = LocalDensity.current.fontScale >= 1.3f // large text: the count under the name, which has the whole width
    Column(Modifier.weight(1f)) {
        Text(c.title.orEmpty(), color = T.text, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 20.sp, maxLines = if (open || c.items.isEmpty()) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
        if (under) Count(c)
    }
    if (!under) Count(c)
    if (c.items.isNotEmpty()) {
        val angle by animateFloatAsState(if (open) 180f else 0f, label = "chapter")
        StrokeIcon(Ico.chevronDown, T.text3, 16.dp, Modifier.rotate(angle))
    }
}
