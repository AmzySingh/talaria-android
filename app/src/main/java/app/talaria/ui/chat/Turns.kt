package app.talaria.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ModelCatalog
import app.talaria.links.CitedReply
import app.talaria.links.Pages
import app.talaria.markdown.MarkdownView
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.common.CopyIcon
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.Dot
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay

/** Copying a whole message: never more than the clipboard can take (too long, it says so and keeps what was there); a failure is said. */
@Composable
fun rememberGuardedCopy(onCopied: () -> Unit): (String) -> Unit {
    val clipboard = LocalClipboardManager.current
    val toaster = app.talaria.ui.common.LocalToaster.current
    return { text ->
        val tooLong = app.talaria.chat.WholeChat.tooLongToCopy(text)
        when {
            tooLong != null -> toaster.explain(tooLong)
            runCatching { clipboard.setText(AnnotatedString(text)) }.isFailure -> toaster.show("Couldn't copy it.")
            else -> onCopied()
        }
    }
}

@Composable
fun UserBubble(sent: String, with: String = "", status: String? = null, onCopied: (() -> Unit)? = null, /** #221: null: it isn't sent, or nobody knows when. */ sentAtMs: Long? = null,
               /** #223: the agent hasn't read it: said in these words, and the bubble is faded. */ unread: String? = null, modifier: Modifier = Modifier.marksQuestion(),
               /** 0.0.9: those of its pictures that are on this phone, shown above the words. [with] says the rest. */ pictures: List<app.talaria.attach.Pic> = emptyList(),
               /** For the "Sent" line: what is drawn beside it ([wingLandsBeside]). */ besideSent: Modifier = Modifier) {
    // #55: a quote of the agent's words ("Ask about this") shows above your own, as a quote, not as what you wrote.
    val (quote, text) = remember(sent) { app.talaria.history.ReplyQuote.split(sent) }
    val copy = rememberGuardedCopy(onCopied ?: {})
    val open = LocalOpenPictures.current
    val shown = open != null && pictures.isNotEmpty()
    val onlyPictures = shown && with.isEmpty() && (text.isBlank() || text.trim() == app.talaria.attach.Parts.NO_WORDS)
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (shown) MessagePictures(pictures, open, Modifier.padding(top = 4.dp, bottom = if (onlyPictures) 0.dp else 6.dp))
        if (quote != null) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text("“$quote”", color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = maxWidth * 0.82f).padding(bottom = 4.dp, end = 6.dp).testTag("replyQuote"))
        }
        if (!onlyPictures) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            // #150: whole-message Copy lives in the selection menu and TalkBack, never a normal tap.
            app.talaria.ui.common.MessageSelection(onCopyMessage = { copy(text) }) {
                val find = app.talaria.markdown.LocalFindWords.current; val mark = app.talaria.markdown.findMark()
                val words = remember(text, with, find, mark) { // only what was written is searched and marked, not the files' line
                    androidx.compose.ui.text.buildAnnotatedString { append(app.talaria.markdown.markMatches(AnnotatedString(text), find, mark)); if (with.isNotEmpty()) append("\n[$with]") }
                }
                val style = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp, color = if (unread == null) T.text else T.text2)
                val copyAction = Modifier.semantics { customActions = listOf(CustomAccessibilityAction("Copy message") { copy(text); true }) }
                val bubble = Modifier.widthIn(max = maxWidth * 0.82f).then(if (unread == null) Modifier.background(T.bubble, T.bubbleShape) else Modifier.background(T.bubble.copy(alpha = 0.5f), T.bubbleShape).border(1.dp, T.line, T.bubbleShape)).padding(horizontal = 16.dp)
                val fold = rememberFold(words.text, style, maxWidth * 0.82f - 32.dp)
                if (fold == null) Text(words, style = style, modifier = bubble.padding(vertical = 11.dp).testTag("userBubble").then(copyAction))
                else FoldedQuestion(sent, words, fold, find, style, bubble.padding(top = 11.dp), Modifier.testTag("userBubble").then(copyAction))
            }
        }
        if (status != null) {
            Text(
                status, color = T.fail, fontFamily = Inter, fontSize = 12.5.sp,
                modifier = Modifier.padding(top = 4.dp, end = 6.dp),
            )
        } else if (unread != null) Text(unread, color = T.text2, fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.padding(top = 4.dp, start = 6.dp, end = 6.dp).testTag("notRead"))
        else MessageTime(SENT, sentAtMs, Modifier.padding(top = 4.dp, end = 6.dp).then(besideSent))
    }
}

/** #223: what is said of a message added to a task until the agent has read it. */
internal const val NOT_READ = "Not read yet"
/** Its task failed first: Hermes still has it, or it stands in the chat, and the model gets it with the next task. */
internal const val MAY_STILL_GET = "The agent may still get this with your next message."

/** #223: messages added to a task: each its own, in the order sent. */
@Composable
internal fun AddedBubbles(all: List<app.talaria.history.AddedWords>, onCopied: () -> Unit, inTask: Boolean = true) {
    if (all.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in all) androidx.compose.runtime.key(a.id) {
            UserBubble(a.words, onCopied = onCopied, sentAtMs = a.sentAtMs, modifier = Modifier.testTag("added"), unread = when (a.state) {
                app.talaria.history.AddedWords.State.Read, app.talaria.history.AddedWords.State.Unsure -> null // an unsure one is a notice, not a bubble
                app.talaria.history.AddedWords.State.Waiting -> NOT_READ
                app.talaria.history.AddedWords.State.Left -> if (inTask) NOT_READ else MAY_STILL_GET
                app.talaria.history.AddedWords.State.InChat -> MAY_STILL_GET
            })
        }
    }
}


/** READ-12: a question that is folded: how many lines it is drawn in, where its first eight end and where its last two begin. */
internal class Fold(val lines: Int, val head: Int, val tail: Int)

/** Counted in lines as they are drawn, so a long text without line breaks folds too. Null: short enough to show whole. */
@Composable
private fun rememberFold(text: String, style: TextStyle, room: androidx.compose.ui.unit.Dp): Fold? {
    if (text.length < 120 && text.count { it == '\n' } < FOLD_OVER) return null
    val measurer = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 0)
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { room.roundToPx() }
    return remember(text, measurer, px, style) {
        val l = measurer.measure(text, style, constraints = androidx.compose.ui.unit.Constraints(maxWidth = px.coerceAtLeast(1)))
        if (l.lineCount <= FOLD_OVER) null else Fold(l.lineCount, l.getLineEnd(FOLD_HEAD - 1, visibleEnd = true), l.getLineStart(l.lineCount - FOLD_TAIL))
    }
}
private const val FOLD_OVER = 12
private const val FOLD_HEAD = 8
private const val FOLD_TAIL = 2

/** About how many letters' room a question takes: a long one is folded. What is under it is found by this (the outline, Find). */
internal fun shownLength(question: String): Int = minOf(question.length, 420)

/** READ-12: the long questions of a chat that were opened, kept by the chat; [before]: one is about to open (true) or close. */
internal class Unfolded(val open: MutableMap<String, Boolean>, val before: (opening: Boolean) -> Unit)
internal val LocalUnfolded = androidx.compose.runtime.compositionLocalOf<Unfolded?> { null }

/** A long question: its first eight lines, "…" and its last two, or all of it. Copy, edit, quote and share never use what is drawn here. */
@Composable
private fun FoldedQuestion(sent: String, words: AnnotatedString, fold: Fold, find: String, style: TextStyle, modifier: Modifier, copyAction: Modifier) {
    val kept = LocalUnfolded.current
    var own by androidx.compose.runtime.saveable.rememberSaveable(sent) { androidx.compose.runtime.mutableStateOf(false) }
    val key = "long:$sent"
    val opened = if (kept != null) kept.open[key] == true else own
    // Find's match in the part that isn't shown: open while it is looked for.
    val found = remember(words.text, fold, find) { app.talaria.markdown.findPattern(find)?.findAll(words.text)?.any { it.range.last >= fold.head && it.range.first < fold.tail } == true }
    Column(modifier) {
        Column(Modifier.semantics(mergeDescendants = true) {}.then(copyAction)) {
            if (opened || found) Text(words, style = style)
            else {
                Text(words.subSequence(0, fold.head), style = style)
                Text("…", style = style.copy(color = T.text3)) // can be selected: words copied across the gap say that there is one
                Text(words.subSequence(fold.tail, words.length), style = style)
            }
        }
        if (!found) androidx.compose.foundation.text.selection.DisableSelection {
            Text(if (opened) "Show less" else "Show all · ${fold.lines} lines", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { if (kept != null) { kept.before(!opened); kept.open[key] = !opened } else own = !opened }
                    .wrapContentHeight().testTag("foldQuestion"))
        } else Spacer(Modifier.size(11.dp))
    }
}

/** "m:ss" while running (§7.4), "h:mm:ss" from an hour on (READ-18). */
fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (s >= 3600) "${s / 3600}:${two(s % 3600 / 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}

/** "2m 14s" when done; "2h 4m" from an hour on (READ-18). */
fun worked(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "${s / 3600}h ${s % 3600 / 60}m" else if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s"
}

@Composable
fun rememberNow(running: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) {
        while (running) { now = System.currentTimeMillis(); delay(1000) }
        now = System.currentTimeMillis()
    }
    return now
}

/**
 * The work log (§7.4): a header that toggles, the live line while collapsed and running,
 * and one row per item when expanded. Open/closed state is keyed by id in the caller's maps.
 */
@Composable
fun WorkLog(
    items: List<LogItem>,
    running: Boolean,
    title: String,
    liveLine: String?,
    elapsed: String?,
    open: Boolean,
    onToggle: () -> Unit,
    isStepOpen: (String) -> Boolean,
    onToggleStep: (String) -> Unit,
    onShowAll: (LogItem.Tool) -> Unit = {},
    /** #56: while the task is only thinking, the word the title starts with, with a light passing across it. */
    lead: String? = null,
    /** 1.10.0: only the steps that failed are listed ("1 step failed" in the title was tapped); null: the title's count isn't a button. */
    failedOnly: Boolean = false,
    onFailedOnly: ((Boolean) -> Unit)? = null,
    /** 1.10.0: in the live line's box, how long since the task last showed progress ("Last update 42s ago"). */
    quiet: String? = null,
    /**
     * 1.11.0 (#117): repeated file steps fold under their folder. Only a chat's saved history asks for it (owner's decision):
     * there each step has its file's whole path. The live log stays as it was: Hermes names a live read by its file name alone.
     */
    foldRepeats: Boolean = false,
    /** VIS-4: a prompt is open: the wing is folded, and the title says it waits, so there is no live line. */
    waiting: Boolean = false,
    /** #191: how much of the end of [liveLine] always shows: the name of the file it is about ([nameLength]). */
    liveLineEnd: Int = 0,
    /** READ-8: the task itself failed or was cut: only then are its failed steps in red. */
    endedBadly: Boolean = false,
    /** READ-2: a finished task's steps open in a sheet (true: only the failed ones), not here. One left open here while it ran stays so until it is closed. */
    onSteps: ((failedOnly: Boolean) -> Unit)? = null,
) {
    val failed = items.count { it is LogItem.Tool && it.status == StepStatus.Fail }
    val failWords = failedWords(failed)
    // Closing the log ends the filter: opened again from the header, it shows every step.
    val toggle = { if (onSteps != null && !open) onSteps(false) else { if (failedOnly) onFailedOnly?.invoke(false); onToggle() } }
    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 1.10.0: "1 step failed" is a button beside the header, not inside it: one tap lists only those steps (the task may still have
        // done its job). Apart, each is its own target, for a finger and for TalkBack. It reads as part of the title (READ-8).
        val failedButton = onFailedOnly != null && failed > 0 && failWords in title
        val chevron = @Composable {
            val angle by animateFloatAsState(if (open) 180f else 0f, label = "chev")
            StrokeIcon(Ico.chevronDown, T.text3, 16.dp, Modifier.rotate(angle))
        }
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        if (items.isNotEmpty() || running) androidx.compose.foundation.layout.FlowRow(Modifier.marksLog().besideCards(), itemVerticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = "Show the steps".takeIf { onSteps != null && !open }, onClick = toggle).padding(vertical = 6.dp)
                    .semantics { if (onSteps == null || open) stateDescription = if (open) "Expanded" else "Collapsed" }.testTag("logHeader"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (running) Wings(18.dp, folded = waiting)
                // The word, then the count and clock; on a narrow screen or with large text the rest goes to the next line.
                if (lead != null && title.startsWith(lead)) androidx.compose.foundation.layout.FlowRow(Modifier.weight(1f, fill = false)) {
                    ShimmerText(lead, T.text2, Modifier.testTag("thinkingWord"))
                    Text(title.removePrefix(lead), color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                }
                else Text(if (failedButton) title.replace(failWords, "") else title, color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                if (!failedButton) chevron()
            }
            if (failedButton) {
                Text("·" + failWords.removePrefix(" ·"), color = if (endedBadly) T.fail else T.text2, fontFamily = Inter, fontSize = 14.sp, fontWeight = if (endedBadly) FontWeight.Medium else null,
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClickLabel = "Show only the failed steps") { if (onSteps != null && !open) onSteps(true) else { onFailedOnly?.invoke(true); if (!open) onToggle() } }
                        .semantics { contentDescription = failWords.removePrefix(" · ") }
                        .wrapContentHeight().padding(horizontal = 4.dp).testTag("failedSteps"))
                // For a finger only: a screen reader has the header for it.
                Box(Modifier.clearAndSetSemantics { }.size(48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = toggle), contentAlignment = Alignment.Center) { chevron() }
            }
        }
        if (running && !open && liveLine != null && !waiting) {
            WithLastUpdate(quiet, liveLine, Modifier.fillMaxWidth().background(T.surface, T.card).border(1.dp, T.lineSoft, T.card).padding(horizontal = 12.dp, vertical = 10.dp).testTag("liveLine")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Dot(T.gold, 7.dp) // still: the wing moves
                    EndKept(liveLine, liveLineEnd, liveStyle(), Modifier.weight(1f))
                    if (elapsed != null) Text(elapsed, style = quietStyle())
                }
            }
        }
        val filtered = failedOnly && failed > 0
        if (open && filtered) OnlyFailed(failed, Modifier.besideCards().padding(start = 6.dp)) { onFailedOnly?.invoke(false) }
        if (open && items.isNotEmpty()) {
            val cards = LocalAnswerCards.current
            val log = remember(items, filtered, foldRepeats, running, cards) { LogLayout.of(items, filtered, foldRepeats, running, cards) }
            DrawsTicks(live = running) { Column(Modifier.besideCards()) { if (log.chapters != null) ChapterRows(log.chapters, isStepOpen, onToggleStep) { LogLine(it, isStepOpen, onToggleStep, onShowAll) }
            else Column(Modifier.logRule(), verticalArrangement = Arrangement.spacedBy(2.dp)) { log.lines.forEach { LogLine(it, isStepOpen, onToggleStep, onShowAll) } } } }
        }
    }
}

@Composable
private fun liveStyle() = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, color = T.text2)
/** For what stands beside it: a line no higher than its own, so the box is as high with a clock or "Last update" as without. */
@Composable
private fun quietStyle() = TextStyle(fontFamily = Inter, fontSize = 12.sp, color = T.text3)

/**
 * The live [line], and [quiet] ("Last update 42s ago") at its right end. Where there isn't room for both, [quiet] has a line of its own,
 * kept free for as long as the box is there: what is read below doesn't move as the words come and go. Nothing is cut for them.
 */
@Composable
private fun WithLastUpdate(quiet: String?, live: String, modifier: Modifier, line: @Composable () -> Unit) {
    val mono = liveStyle(); val style = quietStyle(); val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.ui.layout.Layout({ line(); if (quiet != null) Text(quiet, style = style, modifier = Modifier.testTag("lastUpdate")) }, modifier) { parts, room ->
        val start = 17.dp.roundToPx(); val gap = 10.dp.roundToPx() // where the line's words begin, after the dot, and what keeps the two apart
        fun size(text: String, of: TextStyle) = measurer.measure(text, of, softWrap = false, maxLines = 1).size
        val words = parts.getOrNull(1)?.measure(room.copy(minWidth = 0, minHeight = 0)); val longest = size("Last update 9h 59m ago", style)
        val own = start + size("Writing the answer…", mono).width + gap + longest.width > room.maxWidth || words != null && start + size(live, mono).width + gap + words.width > room.maxWidth
        val width = if (words == null || own) room.maxWidth else room.maxWidth - gap - words.width
        val first = parts[0].measure(room.copy(minWidth = width, maxWidth = width, minHeight = 0))
        val high = maxOf(first.height, longest.height)
        layout(room.maxWidth, if (own) high + maxOf(longest.height, words?.height ?: 0) else high) {
            first.placeRelative(0, (high - first.height) / 2)
            if (own) words?.placeRelative(minOf(start, room.maxWidth - words.width), high) else words?.placeRelative(room.maxWidth - words.width, (high - words.height) / 2)
        }
    }
}

/** 1.10.0: over a log that lists only the failed steps: says so, and the way back to all of them. */
@Composable
internal fun OnlyFailed(failed: Int, modifier: Modifier = Modifier, onAll: () -> Unit) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(if (failed == 1) "Only the failed step" else "Only the $failed failed steps", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.weight(1f))
    Text("All steps", color = T.gold, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onAll).padding(horizontal = 10.dp, vertical = 12.dp).testTag("allSteps"))
}

/** How an open log is laid out, in the chat or in its sheet: in chapters, or (null) in [lines]. [filtered]: only the failed steps. */
internal class LogLayout(val chapters: List<Chapters.Chapter>?, val lines: List<Typeset.Line>) {
    companion object {
        // READ-5: a finished task's log with two notes or more reads as chapters. Only the failed steps are asked for: as before.
        // 1.11.0 (#117): in history, repeated steps fold under their folder; everything else, as before, in its own order.
        fun of(items: List<LogItem>, filtered: Boolean, foldRepeats: Boolean, running: Boolean, cards: Boolean): LogLayout {
            val chapters = if (foldRepeats && !running && !filtered) Chapters.of(items, cards) else null
            val shown = if (filtered) items.filter { it is LogItem.Tool && it.status == StepStatus.Fail } else items
            return LogLayout(chapters, if (chapters != null) emptyList() else if (foldRepeats) Typeset.lines(shown) else shown.map(Typeset::One))
        }
    }
}

@Composable
internal fun LogLine(line: Typeset.Line, isStepOpen: (String) -> Boolean, onToggleStep: (String) -> Unit, onShowAll: (LogItem.Tool) -> Unit) = when (line) {
    is Typeset.One -> LogRow(line.item, isStepOpen(line.item.id), onShowAll) { onToggleStep(line.item.id) }
    is Typeset.Fold -> {
        // A step that is open as others join it in a fold stays in sight: the fold opens with it, once. Closed by the owner with
        // a step still open in it ([shut]), it stays closed.
        val shut = "${line.id}:shut"; val inside = line.steps.any { isStepOpen(it.id) }
        val open = isStepOpen(line.id) || inside && !isStepOpen(shut)
        if (open && !isStepOpen(line.id)) androidx.compose.runtime.SideEffect { if (!isStepOpen(line.id)) onToggleStep(line.id) } // looked at again: the log may be shown twice, in the chat and in its sheet
        FoldRows(line, open, { if (open && isStepOpen(shut) != inside) onToggleStep(shut); onToggleStep(line.id) }) { t -> LogRow(t, isStepOpen(t.id), onShowAll) { onToggleStep(t.id) } }
    }
}

/** The thin line on the left of a log. */
@Composable
internal fun Modifier.logRule(): Modifier = T.logRule.let { c -> padding(start = 6.dp).drawBehind { drawLine(c, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 1.dp.toPx()) }.padding(start = 14.dp) }

@Composable
private fun LogRow(item: LogItem, open: Boolean, onShowAll: (LogItem.Tool) -> Unit, onToggle: () -> Unit) {
    when (item) {
        is LogItem.Note -> Text(app.talaria.history.AnswerCards.plain(item.text, LocalAnswerCards.current), color = T.note, fontFamily = Inter, fontSize = 13.5.sp, fontStyle = FontStyle.Italic, modifier = Modifier.padding(vertical = 4.dp))
        is LogItem.You -> Text(item.text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(vertical = 4.dp))
        is LogItem.Thought -> StepRow("Thought", item.seconds?.let { "for ${it}s" } ?: "", T.text3, StepStatus.Ok, null, item.text.isNotBlank(), open, onToggle, said = "Thought" + (item.seconds?.let { " for ${it}s" } ?: "")) { ThoughtBody(item.text) }
        is LogItem.Tool -> StepRow(item.verb, item.label, T.text, item.status, item.exit ?: item.durationS?.let { fmtDuration(it) }, opens(item), open, onToggle, said = said(item), labelEnd = nameLength(item),
            why = item.why, tick = item.exit == null && !item.unsure, tickDrawn = drawnTick(item), long = item.exit == null && isLong(item)) { StepBody(item) { onShowAll(item) } }
    }
}

/**
 * 1.11.0 (#117): a fold. Closed: ✓, the verb and the folder, then each file's name (on one edge) and time (on one shared right
 * edge). One tap unfolds every original [step], in order; for TalkBack the whole group is one stop that says how many.
 */
@Composable
private fun FoldRows(fold: Typeset.Fold, open: Boolean, onToggle: () -> Unit, step: @Composable (LogItem.Tool) -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onToggle).padding(vertical = 7.dp)
            .semantics { contentDescription = "${fold.verb} ${fold.steps.size} steps in ${fold.folder}"; stateDescription = if (open) "Expanded" else "Collapsed" }
            .testTag("foldHeader"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { StrokeIcon(Ico.check, T.ok, 14.dp) }
            Text(fold.verb, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            // Its own name is what tells it from the others.
            val folder = if (fold.folder.endsWith("/")) fold.folder else fold.folder + "/"
            EndKept(folder, fold.folder.trimEnd('/').substringAfterLast('/').length + 2, TextStyle(fontFamily = Mono, fontSize = 12.5.sp, color = T.text), Modifier.weight(1f))
            Text("${fold.steps.size}", color = T.text3, fontFamily = Inter, fontSize = 12.sp)
            val angle by animateFloatAsState(if (open) 180f else 0f, label = "fold")
            StrokeIcon(Ico.chevronDown, T.text3, 14.dp, Modifier.rotate(angle))
        }
        if (!open) fold.steps.forEach { t ->
            Row(Modifier.fillMaxWidth().padding(start = 25.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(Typeset.name(t), style = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, color = T.text2), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("foldName"))
                t.durationS?.let { Text(fmtDuration(it), color = if (isLong(t)) T.text else T.text3, fontFamily = Inter, fontSize = 12.sp, fontWeight = if (isLong(t)) FontWeight.Medium else null, modifier = Modifier.testTag("foldTime")) }
            }
        }
    }
    if (open) Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { fold.steps.forEach { step(it) } }
}

fun fmtDuration(s: Double): String = when {
    s < 0.05 -> "<0.1s"
    s < 10 -> "%.1fs".format(s)
    s < 60 -> "${s.toInt()}s"
    else -> worked((s * 1000).toLong())
}

/** READ-9: a minute or more stands out a little. */
private fun isLong(t: LogItem.Tool) = (t.durationS ?: 0.0) >= 60

/** A step for a screen reader: what it did, how it went, how long it took, and why if it went wrong. */
private fun said(t: LogItem.Tool): String {
    val how = when (t.status) { StepStatus.Running -> "running"; StepStatus.Waiting -> "waiting for you"; StepStatus.Ok -> t.exit ?: if (t.unsure) "" else "done"; StepStatus.Fail -> "failed" }
    val time = t.durationS?.takeIf { t.status == StepStatus.Ok || t.status == StepStatus.Fail }?.let { ", ${fmtDuration(it)}" }.orEmpty()
    return "${t.verb} ${t.label}" + (if (how.isEmpty()) "" else ", $how") + time + if (t.why.isEmpty()) "" else ". ${t.why}"
}

/** The one place that draws a row of the log. [end]: how long it took, or "exit 1" in its place (READ-8: then no [tick] either); [long] stands out a little (READ-9). */
@Composable
private fun StepRow(verb: String, label: String, labelColor: androidx.compose.ui.graphics.Color, status: StepStatus, end: String?, opens: Boolean, open: Boolean, onToggle: () -> Unit, said: String,
                    labelEnd: Int = 0, why: String = "", tick: Boolean = true, tickDrawn: Modifier = Modifier, long: Boolean = false, body: @Composable () -> Unit) {
    val over = status == StepStatus.Ok || status == StepStatus.Fail
    Column {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                .clickable(enabled = opens, role = Role.Button, onClick = onToggle).padding(vertical = 7.dp)
                .semantics { contentDescription = said; if (opens) stateDescription = if (open) "Expanded" else "Collapsed" },
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                    when (status) {
                        StepStatus.Running -> Spinner(T.gold, 13.dp)
                        StepStatus.Waiting -> Dot(T.gold, 8.dp)
                        StepStatus.Ok -> if (tick) StrokeIcon(Ico.check, T.ok, 14.dp, tickDrawn.testTag("stepTick"))
                        StepStatus.Fail -> StrokeIcon(Ico.cross, T.fail, 13.dp)
                    }
                }
                Text(verb, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                EndKept(label, labelEnd, TextStyle(fontFamily = Mono, fontSize = 12.5.sp, color = labelColor), Modifier.weight(1f))
                if (end != null && over) Text(end, color = if (long) T.text else T.text3, fontFamily = Inter, fontSize = 12.sp, fontWeight = if (long) FontWeight.Medium else null, modifier = Modifier.testTag("stepEnd"))
                if (opens) StrokeIcon(if (open) Ico.chevronUp else Ico.chevronRight, T.text3, 14.dp, Modifier.testTag("stepChevron"))
            }
            if (why.isNotEmpty() && over) Text(why, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 25.dp).testTag("stepWhy"))
        }
        if (open && opens) body()
    }
}

@Composable
fun AnswerFooter(text: String, onCopied: () -> Unit, onEdit: (() -> Unit)?, chatLine: String? = null, cited: CitedReply? = null, onDetails: (() -> Unit)? = null,
                 changes: List<app.talaria.history.FileChange> = emptyList(), onChanges: (() -> Unit)? = null, onSecondOpinion: (() -> Unit)? = null,
                 onReusable: (() -> Unit)? = null, /** READ-2: the steps the reply came from, first in its evidence. */ steps: (@Composable () -> Unit)? = null, /** KEEP-3: the words of the line that asks another agent. */ askOther: String = askWords(emptyList()), /** #221 */ receivedAtMs: Long? = null) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val copy = rememberGuardedCopy(onCopied)
    val pin = LocalPin.current
    val ask = app.talaria.ui.common.LocalAsk.current
    var showSources by remember { androidx.compose.runtime.mutableStateOf(false) }
    var showMore by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (showSources && cited != null) { app.talaria.ui.common.CoversTheChat(); SourcesSheet(cited) { showSources = false } }
    if (showMore) {
        // Like the table explorer, this local sheet covers Undo: a waiting send must be taken back.
        app.talaria.ui.common.CoversTheChat()
        app.talaria.ui.common.Sheet(onDismiss = { showMore = false }, scrolls = true) {
            Text("More reply actions", color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() })
            // What a long press on part of it offers, for all of it.
            if (ask != null) MoreAction("Ask about this reply", "askReply") { showMore = false; ask(text) }
            MoreAction("Share answer", "share") { showMore = false; shareText(ctx, text) }
            if (pin != null) MoreAction("Save answer", "pin") { showMore = false; pin(text) }
            if (onReusable != null) MoreAction("Save this question", "makeReusable") { showMore = false; onReusable() }
            if (onSecondOpinion != null) MoreAction(askOther, "secondOpinion") { showMore = false; onSecondOpinion() }
            // READ-6: the model, the tokens and all the rest of what the phone knows of this reply.
            if (onDetails != null) MoreAction("Reply details", "openDetails") { showMore = false; onDetails() }
            // Of the whole chat, so only words: never a way to this reply's details.
            else if (chatLine != null) Text(chatLine, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp).testTag("chatTotals"))
        }
    }
    Column(Modifier.fillMaxWidth().besideCards(), verticalArrangement = Arrangement.spacedBy(REACH)) {
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        if (steps != null || cited?.sources?.isNotEmpty() == true || (changes.isNotEmpty() && onChanges != null)) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("answerEvidence")) {
                steps?.invoke()
                if (changes.isNotEmpty() && onChanges != null) ChangesPill(changes, onChanges)
                if (cited != null && cited.sources.isNotEmpty()) SourcesPill(cited.sources) { showSources = true }
            }
        }
        ActionRow({ MessageTime(RECEIVED, receivedAtMs, Modifier.padding(horizontal = SIDE)) }) {
            FooterAction("Copy", "Copy answer", "copyAnswer") { copy(text) }
            // #191: "Edit" beside Copy read as editing the answer. It is the owner's question that comes back in the box.
            if (onEdit != null) FooterAction("Ask again", ASK_AGAIN, "edit", onClick = onEdit)
            FooterAction("More", "More reply actions", "answerMore") { showMore = true }
        }
    }
}

// READ-6: the words under a reply are small and close to it, what can be tapped is 48 dp all the same. It reaches [REACH] into the
// empty space above and below, which is as wide as that (the gap between the parts of a turn), so it never lies over a link in the
// reply, the evidence or the next line; and [SIDE] into the margin, so that the first word stands where the other lines beside the cards begin.
internal val REACH = 10.dp
internal val SIDE = 12.dp

/** The words and, behind them, the time; what doesn't fit goes to the next line. [timeAtEnd]: the time at the far side. Reaches out as said above: the row takes less room than it covers. */
@Composable
internal fun ActionRow(time: @Composable () -> Unit, timeAtEnd: Boolean = false, actions: @Composable () -> Unit) =
    androidx.compose.ui.layout.Layout(listOf(actions, time), Modifier.fillMaxWidth().testTag("answerActions")) { (buttons, times), limits ->
        val reach = REACH.roundToPx(); val side = SIDE.roundToPx()
        val room = limits.maxWidth + 2 * side
        val within = androidx.compose.ui.unit.Constraints(maxWidth = room)
        val at = mutableListOf<Triple<androidx.compose.ui.layout.Placeable, Int, Int>>()
        var x = 0; var y = -reach; var line = 0
        for (p in buttons.map { it.measure(within) }) {
            if (x > 0 && x + p.width > room) { x = 0; y += line; line = 0 }
            at += Triple(p, x, y); x += p.width; line = maxOf(line, p.height)
        }
        var bottom = y + line - reach
        times.firstOrNull()?.measure(within)?.let { p ->
            // Beside the words, on their line; or under what can be tapped: then the gap below it is as wide as it is below the words.
            val end = room - p.width
            if (x <= end) at += Triple(p, if (timeAtEnd) end else x, y + reach) else { at += Triple(p, if (timeAtEnd) end else 0, y + line); bottom = y + line + p.height + reach }
        }
        layout(limits.maxWidth, bottom.coerceAtLeast(0)) { at.forEach { (p, px, py) -> p.placeRelative(px - side, py) } }
    }

/** "Ask again" for a screen reader: the word on screen first, then what it does. */
private const val ASK_AGAIN = "Ask again: puts your question back in the message box to change"

/** One of the words under a reply: at the top of the 48 dp it can be tapped in, close to what it is about. */
@Composable
internal fun FooterAction(words: String, label: String, tag: String, onClick: () -> Unit) {
    Text(words, color = T.text2, fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp,
        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.small)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }
            .wrapContentHeight(Alignment.Top).padding(horizontal = SIDE, vertical = REACH).testTag(tag))
}

/** A line of "More". Words wrap at large text sizes. */
@Composable
private fun MoreAction(words: String, tag: String, onClick: () -> Unit) {
    Text(words, color = T.text, fontFamily = Inter, fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = words }
            .wrapContentHeight().padding(horizontal = 12.dp, vertical = 10.dp).testTag(tag))
}

fun shareText(ctx: android.content.Context, text: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
    ctx.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * For the newest reply of a reopened chat: Hermes keeps no model or token count per reply, only the chat's
 * model and running total, so that is what it says (§7.5).
 */
fun chatLine(s: app.talaria.api.SessionDto?): String? {
    val tokens = ((s?.input_tokens ?: 0) + (s?.output_tokens ?: 0)).takeIf { it > 0 }
    val parts = listOfNotNull(s?.model?.takeIf { it.isNotBlank() }?.let { ModelCatalog.shortName(it) }, tokens?.let { "${tokensText(it)} in all" })
    return if (parts.isEmpty()) null else "Chat: " + parts.joinToString(" · ")
}

fun tokensText(n: Long): String = when {
    n >= 999_500 -> "%.1fM tokens".format(n / 1_000_000.0)
    n >= 1_000 -> "${(n + 500) / 1000}k tokens"
    else -> "$n tokens"
}

/** A narrow phone or large text: the words need the room more than the margins do. */
@Composable
private fun tight() = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 340 || androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f

/** 0.0.3: how far the cards and bubbles of a chat stand from its edges. */
@Composable
internal fun chatEdge() = if (tight()) 10.dp else 14.dp

/** A line without a card of its own: 20 dp from the edge, a little further in than the cards. */
@Composable
internal fun Modifier.besideCards(): Modifier = padding(horizontal = 20.dp - chatEdge())

/** 0.0.3: an agent's words in the chat, in a soft card: the same one while they come in, when they are complete and in the history. Nothing to show: no card. */
@Composable
fun Reply(text: String, images: Int, onCopied: () -> Unit, pages: Pages = Pages.None, complete: Boolean = true, /** The answer card it ends with, under a line as wide as the reply. */ card: (@Composable () -> Unit)? = null) {
    if (text.isBlank() && images == 0 && card == null) return
    val side = if (tight()) 14.dp else 16.dp
    Box(Modifier.testTag("replyCard").fillMaxWidth().background(T.reply, T.card).border(1.dp, T.lineSoft, T.card).then(if (card == null) Modifier.padding(horizontal = side, vertical = 14.dp) else Modifier)) {
        if (card == null) Answer(text, images, onCopied, pages, complete)
        else Column {
            if (text.isNotBlank() || images > 0) {
                Box(Modifier.padding(start = side, end = side, top = 14.dp)) { Answer(text, images, onCopied, pages, complete) }
                Box(Modifier.padding(top = 14.dp).fillMaxWidth().height(1.dp).background(T.line))
            }
            Box(Modifier.padding(start = side, end = side, top = 12.dp, bottom = 14.dp)) { card() }
        }
    }
}

/** The words and tables of a reply or a helper's report, without a card: a report has its own. */
@Composable
fun Answer(text: String, images: Int, onCopied: () -> Unit, pages: Pages = Pages.None, complete: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (text.isNotBlank()) MarkdownView(text, Modifier.fillMaxWidth().testTag("answer"), pages, complete, onCopied)
        if (images > 0) {
            Box(Modifier.fillMaxWidth().heightIn(min = 64.dp).background(T.surface, T.small).border(1.dp, T.lineSoft, T.small), contentAlignment = Alignment.Center) {
                Text("${images} picture${if (images > 1) "s" else ""} in this reply can't be shown here", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun SkeletonRow() {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth(0.7f).size(height = 12.dp, width = 0.dp).background(T.surface, RoundedCornerShape(6.dp)))
        Box(Modifier.fillMaxWidth(0.45f).size(height = 12.dp, width = 0.dp).background(T.surface, RoundedCornerShape(6.dp)))
    }
}

@Composable
fun StatusLine(text: String) =
    Text(text, color = T.text3, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Normal)
