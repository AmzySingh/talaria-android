package app.talaria.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.history.Plan
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

internal fun stepsIn(log: List<LogItem>) = log.count { it is LogItem.Tool }
internal fun failedIn(log: List<LogItem>) = log.count { it is LogItem.Tool && it.status == StepStatus.Fail }

/** READ-2: " · plan 6 of 7", at the end of the line above the answer. */
internal fun planWords(plan: Plan?) = if (plan == null) "" else " · plan ${plan.done} of ${plan.of}"

/** READ-2: a finished task's steps, with its line above the answer as their [title]. [folds]: they are the saved history's own, as in [WorkLog]. [turn]: the turn (or task) they are of. */
data class StepsAsk(val title: String, val items: List<LogItem>, val plan: Plan? = null, val endedBadly: Boolean = false, val folds: Boolean = false, val turn: String = "")

/** Names for the rows of a lazy list, counted from the end: a step that is there twice has two, and older ones coming in above change none. */
private fun names(ids: List<String>): List<String> { val seen = HashMap<String, Int>(); return ids.asReversed().map { id -> "$id#${seen.merge(id, 1, Int::plus)}" }.asReversed() }

/** Some models count their steps from 0 again within an answer: of those with one name the last keeps it, and each before it gets one of its own. */
internal fun eachNamed(log: List<LogItem>): List<LogItem> {
    val seen = HashMap<String, Int>()
    return log.asReversed().map { i -> val n = seen.getOrDefault(i.id, 0) + 1; seen[i.id] = n; if (i is LogItem.Tool && n > 1) i.copy(id = "${i.id}#$n") else i }.asReversed()
}

/** READ-2: the plan, then every step, in a sheet of full height: the chat behind it stays as it is. Which steps are open is the chat's to keep. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StepsSheet(ask: StepsAsk, failedOnly: Boolean, onFailedOnly: (Boolean) -> Unit, isStepOpen: (String) -> Boolean, onToggleStep: (String) -> Unit, onShowAll: (LogItem.Tool) -> Unit, onDismiss: () -> Unit, state: LazyListState = rememberLazyListState()) {
    val failed = failedIn(ask.items); val filtered = failedOnly && failed > 0
    val cards = LocalAnswerCards.current
    val log = remember(ask.items, filtered, ask.folds, cards) { LogLayout.of(ask.items, filtered, ask.folds, running = false, cards) }
    val names = remember(log) { names(log.chapters?.map { it.id } ?: log.lines.map { if (it is Typeset.Fold) it.id else (it as Typeset.One).item.id }) }
    Sheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight().testTag("stepsSheet"), state) {
            item("title") {
                FlowRow(Modifier.padding(start = 4.dp, bottom = 10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(ask.title, color = T.heading, fontFamily = Inter, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() }.testTag("stepsTitle"))
                    if (failed > 0 && !filtered) Text(failedWords(failed).removePrefix(" · "), color = if (ask.endedBadly) T.fail else T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 8.dp).heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Show only the failed steps") { onFailedOnly(true) }
                            .wrapContentHeight().padding(horizontal = 4.dp).testTag("failedSteps"))
                }
            }
            if (filtered) item("only") { OnlyFailed(failed, Modifier.padding(start = 4.dp, bottom = 10.dp)) { onFailedOnly(false) } }
            else if (ask.plan != null) item("plan") { Box(Modifier.padding(bottom = 10.dp)) { PlanCard(ask.plan, stopped = ask.endedBadly, startsOpen = true) } }
            if (log.chapters != null) itemsIndexed(log.chapters, key = { i, _ -> names[i] }) { i, c -> ChapterRow(c, i == 0, isStepOpen, onToggleStep) { LogLine(it, isStepOpen, onToggleStep, onShowAll) } }
            else itemsIndexed(log.lines, key = { i, _ -> names[i] }) { _, l -> Column(Modifier.logRule().padding(bottom = 2.dp)) { LogLine(l, isStepOpen, onToggleStep, onShowAll) } }
        }
    }
}

/** READ-2: "40 steps · 2 failed" under a reply. */
@Composable
internal fun StepsPill(log: List<LogItem>, endedBadly: Boolean, onClick: () -> Unit) {
    val steps = stepsIn(log); val failed = failedIn(log); val red = T.fail
    Box(
        Modifier.testTag("steps").heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.row).border(1.dp, T.lineTap, T.row).clickable(role = Role.Button, onClickLabel = "Show the steps", onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(buildAnnotatedString {
            append("$steps ${if (steps == 1) "step" else "steps"}")
            if (failed > 0) { append(" · "); if (endedBadly) withStyle(SpanStyle(color = red)) { append("$failed failed") } else append("$failed failed") }
        }, color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
    }
}
