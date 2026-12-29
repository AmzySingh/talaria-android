package app.talaria.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.talaria.chat.ChatModel
import app.talaria.history.AnswerCards
import app.talaria.history.Turn
import app.talaria.links.Pages
import app.talaria.links.Sources
import app.talaria.markdown.FullScreenTable
import app.talaria.markdown.OpenTable
import app.talaria.run.RunUi

/** The table of this chat that is read full screen, with the words of its reply as [LiveTurn] and [HistoryTurn] show them. A task that ended has its turn in the history. */
@Composable
internal fun ChatTable(open: OpenTable, model: ChatModel, live: List<RunUi>, turns: List<Turn>, onCopied: () -> Unit) {
    val from = open.turn ?: return
    val s = live.firstOrNull { it.localId == from }
    val turn = if (s != null) null else turns.firstOrNull { it.key == from } ?: turns.firstOrNull { model.tookOver[it.key] == from }
    val running = s != null && s.outcome == null && !s.sendFailed && !s.lost
    // Ended, but its last words didn't come in as they were written: only the saved reply has them all.
    val whole = s == null || !running && s.finalText.trim().endsWith(s.output.orEmpty().trim())
    val cards = LocalAnswerCards.current
    val text = remember(s?.finalText, running, turn, cards) {
        if (s != null) AnswerCards.read(s.finalText, cards, arriving = running).words
        else turn?.let { Sources.read(AnswerCards.read(it.answer, cards).words, it.pages).text }
    }
    FullScreenTable(open, s?.localId ?: turn?.key, text, turn?.pages ?: Pages.None, complete = !running, whole, onCopied)
}
