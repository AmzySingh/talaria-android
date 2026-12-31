package app.talaria.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.chat.ChatModel
import app.talaria.run.RunUi
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.reduceMotion
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** #117: the approval open on the decision desk while it still waits: answered, expired or replaced, there is none. */
fun deskPrompt(model: ChatModel, s: RunUi?): Prompt? =
    model.desk?.let { d -> s?.prompts?.firstOrNull { it.kind == Prompt.Kind.Approval }?.takeIf { (it.id to it.generation) == d } }

/**
 * #117: the decision desk: an approval over the whole chat. Its [header] is pinned at the top and its [buttons] at the bottom when they leave the command
 * room; on a short screen (sideways, a large font, the wider choices open) all of it scrolls as one ([scroll], [byHand]), as the card does, so the command
 * and every button can still be reached. [onMoved]: it went from the one to the other, which moves every button.
 */
@Composable
internal fun ApprovalDesk(
    p: Prompt, agentName: String, place: InView, standing: Standing, scroll: ScrollState, byHand: ByHand, modifier: Modifier,
    onClose: () -> Unit, onMoved: () -> Unit, header: @Composable () -> Unit, buttons: @Composable () -> Unit,
) {
    BackHandler(enabled = !LocalLocked.current, onBack = onClose)
    val scope = rememberCoroutineScope()
    val still = reduceMotion()
    SideEffect { place.toEnd = { scope.launch { if (still) scroll.scrollTo(scroll.maxValue) else scroll.animateScrollTo(scroll.maxValue) } } }
    // Pinned or one column, as last laid out. A switch (the wider choices opened or closed) moves every button: the same
    // pause as opening the desk, from the layout itself, so no frame goes by with the buttons moved and working.
    val laid = remember { arrayOfNulls<Int>(1) }
    BoxWithConstraints(modifier.fillMaxSize().standing(standing).background(T.raised, T.card).border(1.5.dp, T.askBorder, T.card)
        .semantics { paneTitle = "Review approval" }.testTag("approvalDesk")) {
        val room = maxHeight; val roomPx = constraints.maxHeight
        Layout(
            contents = listOf<@Composable () -> Unit>(
                { DeskTop(onClose, header) },
                { DeskMiddle(p, agentName, place) },
                // In thumb reach, whatever scrolls above.
                { Column(Modifier.fillMaxWidth().padding(14.dp).testTag("deskButtons"), verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons() } },
            ),
            modifier = Modifier.fillMaxWidth().byHand(byHand).verticalScroll(scroll),
        ) { (top, middle, bottom), c ->
            val loose = c.copy(minHeight = 0, maxHeight = Constraints.Infinity)
            val t = top.first().measure(loose); val b = bottom.first().measure(loose)
            val left = roomPx - t.height - b.height
            // Pinned only with a tall enough screen and room left for the command; else its whole height, in the one scroll.
            // The line that says there is more takes its room on top of the command's.
            val all = middle.first().maxIntrinsicHeight(c.maxWidth)
            val more = if (all > left) maxOf(48.dp.roundToPx(), (MORE_SIZE.toPx() * (MORE_LINE.value / MORE_SIZE.value) * 2).toInt() + 2) else 0
            val pin = room >= DESK_PINNED_MIN && left >= DESK_MIDDLE_MIN.roundToPx() + more
            val shape = if (pin) 0 else 1
            if (laid[0] != null && laid[0] != shape) onMoved()
            laid[0] = shape
            val h = if (pin) left else all
            val m = middle.first().measure(Constraints.fitPrioritizingWidth(c.minWidth, c.maxWidth, h, h)) // (higher than it can ask for: the rest scrolls inside)
            layout(c.maxWidth, t.height + h + b.height) { t.place(0, 0); m.place(0, t.height); b.place(0, t.height + h) }
        }
    }
}

/** Who asks, and how long is left. Pulled down, or Back, it is a card again. */
@Composable
private fun DeskTop(onClose: () -> Unit, header: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().pull(up = false, onClose).padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp).testTag("deskTop")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(start = 48.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).background(T.lineStrong, RoundedCornerShape(2.dp)))
            }
            Text("Back to chat", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp,
                modifier = Modifier.heightIn(min = 48.dp).clip(T.chip).clickable(role = Role.Button, onClick = onClose).wrapContentHeight().padding(horizontal = 6.dp).testTag("deskClose"))
        }
        header()
    }

/**
 * The whole of the command or the file change, as long as it is; while some of it is out of sight below, that is said over the buttons. Another command (or an
 * explanation above it) is read from its top, not from where the last one was left.
 */
@Composable
private fun DeskMiddle(p: Prompt, agentName: String, place: InView) {
    val shown = look(p)
    val read = key(shown) { rememberScrollState() }
    val scope = rememberCoroutineScope()
    val jump = reduceMotion()
    var top by remember { mutableFloatStateOf(0f) }
    Column(Modifier.fillMaxWidth().onGloballyPositioned { top = it.positionInWindow().y }) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(read).padding(horizontal = 14.dp).testTag("deskMiddle"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AskedBecause(p)
            p.explanation?.let { ExplanationRows(it, agentName, full = true) }
            key(shown) { Proposed(p, place) }
        }
        // (Not measured yet, its end isn't known. With only the box's edge below, or what Hermes sent as text under a change, there is no more of it.)
        if (read.canScrollForward && read.maxValue != Int.MAX_VALUE && !place.endShows && !(p.change != null && place.endAt <= top)) Text(if (p.change != null) MORE_OF_CHANGE else MORE_BELOW, color = T.gold, fontFamily = Inter, fontSize = MORE_SIZE, lineHeight = MORE_LINE, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Scroll down") {
                val page = read.viewportSize * 0.8f
                scope.launch { if (jump) read.scrollBy(page) else read.animateScrollBy(page) }
            }.wrapContentHeight().padding(horizontal = 14.dp).testTag("deskMore"))
    }
}

/** #117: a slide of the finger up (or down) past [PULL_DP] calls [then], once. Only a view changes with it. */
internal fun Modifier.pull(up: Boolean, then: () -> Unit): Modifier = composed {
    val now by rememberUpdatedState(then)
    pointerInput(up) {
        val far = PULL_DP.dp.toPx()
        var moved = 0f; var done = false
        detectVerticalDragGestures(onDragStart = { moved = 0f; done = false }) { change, dy ->
            moved += dy; change.consume()
            if (!done && (if (up) moved < -far else moved > far)) { done = true; now() }
        }
    }
}

private const val PULL_DP = 40
internal val DESK_MARGIN = 8.dp
/** #117: below this, or with less than [DESK_MIDDLE_MIN] left for the command, the desk scrolls as one. */
private val DESK_PINNED_MIN = 420.dp
private val DESK_MIDDLE_MIN = 100.dp // of the command itself: a few lines at twice the font on a small phone
internal const val MORE_BELOW = "More of the command below"
internal const val MORE_OF_CHANGE = "More of the change below"
private val MORE_SIZE = 13.5.sp
private val MORE_LINE = 18.sp // "More of the command below" can take two. Android enlarges small text more than large, so a line is worked out from its letters' size
