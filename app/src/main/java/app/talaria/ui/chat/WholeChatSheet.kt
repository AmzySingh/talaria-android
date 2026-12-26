package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import app.talaria.ui.common.PillButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.HermesClient
import app.talaria.history.Transcript
import app.talaria.history.cardsAsWords
import app.talaria.chat.WholeChatPages
import app.talaria.markdown.MarkdownView
import app.talaria.markdown.drawnWords
import app.talaria.markdown.findPattern
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.Spinner
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/**
 * #56: the whole chat as the agent keeps it, with what a compaction summarised: read only, in the agent's own order, apart
 * from the chat (nothing here changes it). Older pages come as it's scrolled up.
 * #110: opened from Find with its [find] words: only the messages that hold them, the words marked, and an older page only
 * when asked for (each one is a request to the agent).
 */
@Composable
fun WholeChatSheet(client: HermesClient, sessionId: String, agentName: String, find: String = "", onDismiss: () -> Unit) {
    val pages = remember(sessionId) { WholeChatPages(client, sessionId) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pages) { pages.loadMore() }
    val cards = LocalAnswerCards.current
    val turns = remember(pages.rows, cards) { Transcript.turns(pages.rows).map { it.cardsAsWords(cards) } }
    val searching = remember { find.isNotBlank() }
    var words by remember { mutableStateOf(find) }
    val q = words.trim()
    val pattern = remember(q) { findPattern(q) }
    val drawn = remember(turns) { HashMap<String, List<String>>() } // the words as shown below, worked out once per turn
    fun parts(t: app.talaria.history.Turn) = drawn.getOrPut(t.key) { listOf(if (t.machine) drawnWords(t.result) else ownWords(t.userText.orEmpty()), drawnWords(t.readable)).filter { it.isNotBlank() } }
    val shown = if (pattern == null) turns else turns.filter { t -> parts(t).any { pattern.containsMatchIn(it) } }
    Sheet(onDismiss) {
        Text("The whole chat, with summarised messages", color = T.text, fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        Text("As $agentName keeps it, earlier messages included. Read only.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        if (searching) {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.surface, T.pill).border(1.dp, T.lineSoft, T.pill).padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (words.isEmpty()) Text("Find", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, modifier = Modifier.clearAndSetSemantics { }) // the box says it
                BasicTextField(words, { words = it }, singleLine = true, textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Find in the whole chat" }.testTag("wholeFindText"))
            }
            // Never "the whole chat" unless every page was read; nothing at all read is no count (the list says why).
            if (pattern != null && turns.isNotEmpty()) {
                val messages = turns.sumOf { parts(it).size }
                val found = shown.sumOf { t -> parts(t).count { pattern.containsMatchIn(it) } }
                val where = "${if (pages.hasMore) "the newest" else "all"} $messages ${if (messages == 1) "message" else "messages"}"
                Text(if (found == 0) "No match in $where." else "$found ${if (found == 1) "match" else "matches"} in $where.", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp).testTag("wholeFindWords").semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        CompositionLocalProvider(app.talaria.markdown.LocalFindWords provides q, LocalClockFace provides rememberClockFace()) { // the words marked, as Find marks them in the chat
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp).testTag("wholeChat"), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(shown.asReversed(), key = { it.key }) { t ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (t.machine) { if (t.result.isNotBlank()) MarkdownView(t.result) }
                    else t.userText?.let { UserBubble(it, sentAtMs = t.sentAtMs) }
                    if (t.readable.isNotBlank()) MarkdownView(t.readable)
                    if (t.answer.isNotBlank()) MessageTime(RECEIVED, t.repliedAtMs)
                }
            }
            item("more") {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    when {
                        pages.loading -> Spinner(T.text3, 16.dp)
                        pages.failed -> Text("Couldn't load these messages. Tap to try again.", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                            modifier = Modifier.heightIn(min = 44.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) { scope.launch { pages.loadMore() } }.padding(vertical = 12.dp))
                        // Finding (also with the words cleared): the top is in view at once, so each older page waits for a tap.
                        pages.hasMore && searching -> PillButton(if (q.isEmpty()) "Show older messages" else "Search older messages", { scope.launch { pages.loadMore() } }, height = 48.dp, modifier = Modifier.testTag("wholeFindOlder"))
                        // The top is in view: the next older page, on the sheet's own scope (this item turns into the spinner as it starts,
                        // which would cancel a load begun here).
                        pages.hasMore -> LaunchedEffect(pages.rows.size) { scope.launch { pages.loadMore() } }
                        else -> Text("The start of the chat", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                    }
                }
            }
        }
        }
    }
}
