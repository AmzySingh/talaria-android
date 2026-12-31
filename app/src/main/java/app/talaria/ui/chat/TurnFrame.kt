package app.talaria.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.unit.dp
import app.talaria.links.Pages
import app.talaria.markdown.CodeWraps
import app.talaria.markdown.LocalCodeWraps
import app.talaria.ui.common.LocalShowInResults

/** The parts a turn is drawn from: [liveParts] of a task as it runs, [savedParts] of a finished turn. */
internal class TurnParts(
    /** The question, and what was said and done before the last words added to the task. */
    val above: @Composable () -> Unit,
    /** False for a message that wasn't sent: then there is nothing under it. */
    val answered: Boolean = true,
    val over: Boolean = true,
    val steps: @Composable () -> Unit = {},
    val noteIsReply: Boolean = false,
    val note: @Composable () -> Unit = {},
    val words: Words? = null,
    val under: @Composable () -> Unit = {},
)

/** The reply itself. [turn]: by which name the chat keeps what was opened in it. */
internal class Words(
    val turn: String, val text: String, val onCopied: () -> Unit, val images: Int = 0, val pages: Pages = Pages.None, val complete: Boolean = true,
    val results: ((String) -> Unit)? = null, val card: (@Composable () -> Unit)? = null,
)

/**
 * A turn, live or saved. Both are drawn here, by the same calls: as a task ends, the reply on the screen goes on as the saved one, and only what is different
 * about that is made anew. A very long reply made as a whole again stopped the screen for as long as that took. [wrapped]: [CodeWraps].
 */
@Composable
internal fun TurnFrame(p: TurnParts, wrapped: MutableMap<String, Boolean>) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        p.above()
        if (p.answered) StepsAndReply(over = p.over, steps = p.steps, noteIsReply = p.noteIsReply, note = p.note) {
            p.words?.let { w ->
                val turn = rememberUpdatedState(w.turn)
                CompositionLocalProvider(LocalCodeWraps provides remember(wrapped) { CodeWraps(wrapped, turn) }, LocalShowInResults provides w.results) {
                    Reply(w.text, w.images, w.onCopied, w.pages, w.complete, w.card)
                }
            }
            p.under()
        }
    }
}
