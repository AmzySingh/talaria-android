package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.Evidence
import app.talaria.run.LogItem
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** #117 (7): words chosen in a reply, and the steps of its task whose results are looked through ([previews]: only the stream's previews). */
data class ResultsAsk(val words: String, val steps: List<LogItem.Tool>, val previews: Boolean)

/**
 * "Matching results": the lines of the reply's step results that hold the words, each under the step that printed it with a
 * line either side. Only what the phone has; nothing is fetched. It says what it couldn't look through, and never calls a
 * match proof. Tapping a step opens its whole output on its first line here (READ-14), as "Show all" in the log does. [output] is [app.talaria.chat.ChatModel.stepOutput].
 */
@Composable
fun MatchingResultsSheet(ask: ResultsAsk, output: (LogItem.Tool) -> Pair<String, Int?>, onOpen: (LogItem.Tool) -> Unit, onDismiss: () -> Unit) {
    // Off the main thread: results can be 100,000 characters each.
    @android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // it does: lint doesn't see through withContext
    val found by produceState<Evidence.Found?>(null, ask) {
        value = withContext(Dispatchers.Default) { Evidence.find(ask.words, ask.steps.map { t -> output(t).let { (text, cut) -> Evidence.source(t, text, cut, ask.previews) } }) }
    }
    Sheet(onDismiss) {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState()).testTag("matchingResults"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text("Matching results", color = T.text, fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                val w = ask.words.trim().replace(Regex("\\s+"), " ")
                Text("Lines in this reply's steps that contain “${if (w.length > 80) w.take(79).trimEnd() + "…" else w}”", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp)
            }
            val f = found
            if (f == null) Text("Looking…", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            else {
                Evidence.notes(f).forEach { Text(it, color = T.gold, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.testTag("resultsNote")) }
                var last: LogItem.Tool? = null
                f.hits.forEach { h ->
                    // One heading per step, over its lines.
                    if (h.step.id != last?.id) StepHeading(h.step) { onOpen(h.step) }
                    last = h.step
                    Match(h, f.words.length)
                }
            }
        }
    }
}

@Composable
private fun StepHeading(step: LogItem.Tool, onOpen: () -> Unit) {
    // The label is the agent's text: one plain line, never markup.
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Show all output", onClick = onOpen).padding(vertical = 6.dp).testTag("matchStep"),
        verticalAlignment = Alignment.CenterVertically) {
        Text("${step.verb} ", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp)
        Text(step.label, style = TextStyle(fontFamily = Mono, fontSize = 13.sp, color = T.text), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("Show all", color = T.gold, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
private fun Match(h: Evidence.Hit, length: Int) {
    val at = h.at.coerceIn(0, h.text.length)
    val end = (at + length).coerceIn(at, h.text.length)
    Column(Modifier.fillMaxWidth().testTag("matchLine")) {
        Text("Line ${h.number}", color = T.text3, fontFamily = Inter, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        SelectionContainer {
            Text(
                buildAnnotatedString {
                    h.before.forEach { withStyle(SpanStyle(color = T.text3)) { append(it) }; append("\n") }
                    withStyle(SpanStyle(color = T.text2)) {
                        append(h.text.substring(0, at))
                        withStyle(SpanStyle(background = T.goldTint, color = T.text)) { append(h.text.substring(at, end)) }
                        append(h.text.substring(end))
                    }
                    h.after.forEach { append("\n"); withStyle(SpanStyle(color = T.text3)) { append(it) } }
                },
                style = TextStyle(fontFamily = Mono, fontSize = 12.sp, lineHeight = 18.6.sp),
                modifier = Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}
