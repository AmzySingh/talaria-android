package app.talaria.ui.chat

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatModel
import app.talaria.history.AnswerCard
import app.talaria.history.Turn
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** Settings → Replies → Answer cards. Off: a block in a reply is the text it is, everywhere. */
val LocalAnswerCards = compositionLocalOf { false }

/**
 * What a reply's card can do just now. [live]: its buttons can be tapped, only ever those of the newest reply ([ChatModel.cardOpen]); [waits]: the
 * one that was, on its way out. Neither: an old card, whose options are words, the one in [chosen] (what the owner said next) with a tick.
 */
internal data class CardState(val live: Boolean = false, val waits: String? = null, val chosen: String? = null)

/** What the owner said after each reply, by its row's key; from the chat as it is, so nothing has to be remembered. With something attached it was more than a button's words. */
internal fun saidNext(turns: List<Turn>, live: List<RunUi>, said: (Turn) -> String?): Map<String, String> = buildMap {
    var next: String? = null
    for (s in live.asReversed()) { next?.let { put("live-${s.localId}", it) }; next = if (s.files.isEmpty()) s.userText.trim() else "" }
    for (t in turns.asReversed()) {
        next?.let { put("turn-${t.key}", it) }
        if (t.userText != null && !t.machine && !t.fromHermes) next = if (t.userImages > 0 || t.userFiles.isNotEmpty()) "" else said(t)?.trim()
    }
}

/** How long a card has to stand still before a tap on it counts. */
private const val STANDS_STILL_MS = 500L

/** Whether a tap was meant for what is there: its finger has to come down after the card has stood still for a moment, as it is now. A screen reader's or a keyboard's always is. */
private class Meant {
    private var since = 0L
    private var at: Any? = null
    private var shown: CardState? = null
    private var early = false
    private fun moved() { since = android.os.SystemClock.uptimeMillis() }
    /** Where it is, and how large. */
    fun stands(place: Any) { if (place != at) { at = place; moved() } }
    fun shows(state: CardState) { if (state != shown) { shown = state; moved() } }
    fun down() { if (android.os.SystemClock.uptimeMillis() - since < STANDS_STILL_MS) early = true }
    fun up() { early = false }
    fun tap(what: () -> Unit) { if (!early) what() }
}

private fun Modifier.meant(m: Meant) = onGloballyPositioned { m.stands(it.positionInWindow() to it.size) }
    .pointerInput(m) { awaitPointerEventScope { while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        if (e.changes.any { it.changedToDownIgnoreConsumed() }) m.down()
        if (e.changes.none { it.pressed }) { awaitPointerEvent(PointerEventPass.Final); m.up() } // after the tap itself
    } } }

/**
 * The card at the end of a reply, inside the reply's own card and under a thin line. Its buttons send a message and look like nothing else: never
 * filled in the accent, as what allows a step is. [left]: how long until the one in [CardState.waits] goes (ms).
 */
@Composable
internal fun CardView(card: AnswerCard, state: CardState, left: () -> Long, onSend: (String) -> Unit, onUndo: () -> Unit) {
    val large = LocalDensity.current.fontScale >= 1.5f
    val meant = remember { Meant() }
    SideEffect { meant.shows(state) }
    Column(Modifier.fillMaxWidth().testTag("answerCard").meant(meant)) {
        if (card.title != null) Text(card.title, color = T.heading, fontFamily = Inter, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 5.dp).semantics { heading() })
        for ((name, value) in card.facts) {
            val row = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("cardFact").semantics(mergeDescendants = true) { }
            if (large) Column(row) { FactName(name); FactValue(value) }
            else Row(row, horizontalArrangement = Arrangement.spacedBy(14.dp)) { FactName(name, Modifier.weight(0.38f)); FactValue(value, Modifier.weight(0.62f)) }
        }
        if (card.buttons.isEmpty()) return@Column
        if (card.facts.isNotEmpty() || card.title != null) Spacer(Modifier.height(6.dp))
        for ((i, words) in card.buttons.withIndex()) when {
            state.waits == words -> Going(words, large, left) { meant.tap(onUndo) }
            state.live || state.waits != null -> SendsWords(words, faded = state.waits != null, Modifier.testTag("cardButton$i")) { meant.tap { onSend(words) } }
            else -> Option(words, chosen = state.chosen == words)
        }
        if (state.live || state.waits != null) Text(if (state.waits != null) "Sending your message…" else "A tap sends these words as your message.", color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, lineHeight = 17.5.sp,
            modifier = Modifier.padding(top = 10.dp).testTag("cardHint"))
    }
}

@Composable private fun FactName(s: String, m: Modifier = Modifier) = Text(s, color = T.text3, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = m)
@Composable private fun FactValue(s: String, m: Modifier = Modifier) = Text(s, color = T.text, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = m)
@Composable private fun Words(s: String, color: androidx.compose.ui.graphics.Color, m: Modifier = Modifier) =
    Text(s, color = color, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, modifier = m)

/** [faded]: another one is on its way; a tap says so. */
@Composable
private fun SendsWords(words: String, faded: Boolean, modifier: Modifier, onTap: () -> Unit) {
    Row(Modifier.padding(top = 8.dp).then(modifier).fillMaxWidth().heightIn(min = 48.dp).clip(T.row).border(1.dp, if (faded) T.line else T.lineStrong, T.row)
        .clickable(role = Role.Button, onClick = onTap).semantics { contentDescription = "Send: $words" }.padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Words(words, if (faded) T.text3 else T.text, Modifier.weight(1f).clearAndSetSemantics { })
        if (!faded) StrokeIcon(Ico.send, T.text3, 16.dp)
    }
}

/** Tapped: "4 s  Undo" where the arrow was. Only Undo can be tapped, so that a second tap on the words takes nothing back. */
@Composable
private fun Going(words: String, large: Boolean, left: () -> Long, onUndo: () -> Unit) {
    val undo: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            Text("${(left() + 999) / 1000} s", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.clearAndSetSemantics { }.testTag("cardLeft"))
            Box(Modifier.testTag("cardUndo").heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Undo send", onClick = onUndo)
                // Said once, not each second, as with the box's own wait.
                .clearAndSetSemantics { contentDescription = "Sending in a few seconds. Undo."; liveRegion = LiveRegionMode.Polite; role = Role.Button; onClick("Undo send") { onUndo(); true } }
                .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text("Undo", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    val box = Modifier.padding(top = 8.dp).testTag("cardGoing").fillMaxWidth().heightIn(min = 48.dp).border(1.dp, T.text2, T.row).padding(start = 14.dp, end = 2.dp)
    if (large) Column(box) { Words(words, T.text, Modifier.padding(top = 9.dp, end = 12.dp)); Box(Modifier.align(Alignment.End)) { undo() } }
    else Row(box, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Words(words, T.text, Modifier.weight(1f).padding(vertical = 9.dp)); undo() }
}

/** An old card's option: words, and nothing to tap. */
@Composable
private fun Option(words: String, chosen: Boolean) {
    Row(Modifier.padding(top = 2.dp).fillMaxWidth().heightIn(min = 34.dp).padding(vertical = 3.dp).testTag(if (chosen) "cardChosen" else "cardOption")
        .semantics(mergeDescendants = true) { if (chosen) stateDescription = "You chose this" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(15.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { if (chosen) StrokeIcon(Ico.check, T.ok, 15.dp) else Text("·", color = T.text3, fontFamily = Inter, fontSize = 14.5.sp) }
        Text(words, color = if (chosen) T.text2 else T.text3, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
    }
}
