package app.talaria.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.talaria.api.ApprovalDeadline
import app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
import app.talaria.api.Prompt
import app.talaria.api.approvalDeadline
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** §7.6: Allow once and Deny in front, the wider choices a step behind them, quiet countdown, one prompt at a time. */
@Composable
fun ApprovalCard(
    p: Prompt, agentName: String, index: Int, total: Int, mayTap: () -> Boolean = { true },
    /** #117: the agent's mark, before its name. */
    signature: (@Composable () -> Unit)? = null,
    /**
     * #117, the decision desk: [desk] lays the same card out over the whole chat (the agent pinned at the top, the command
     * scrolling, the buttons at the bottom); [onDesk] opens or closes it. Only the view changes: every answer is still a tap
     * on a button below, under the same rules. No [onDesk], no desk.
     */
    desk: Boolean = false, onDesk: ((open: Boolean) -> Unit)? = null, modifier: Modifier = Modifier,
    estimatedMinutes: Int = DEFAULT_APPROVAL_TIMEOUT_MINUTES,
    elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    answer: Answering = remember(asked(p)) { Answering() },
    /** Of the approvals behind this one, the first to run out. [total] counts the questions behind it too. */
    next: ApprovalDeadline? = null,
    /**
     * The end of this exact prompt's command has been on screen; no Allow of any kind works before that. [place] says whether
     * it shows, [clearTo] down to where nothing lies over it, and while [unseen] (a sheet, the app lock) nothing counts.
     */
    readToEnd: MutableState<Boolean> = remember(look(p)) { mutableStateOf(false) },
    place: InView = remember(look(p), desk) { InView() }, clearTo: () -> Float = { Float.MAX_VALUE }, unseen: Boolean = false,
    /** The upper edge of what can be seen: a command that ends above it is read by scrolling up. */
    viewTop: () -> Float = { 0f },
    /** How far a finger has scrolled what the card stands in. */
    scrolled: () -> Int = { 0 },
    onChoice: (choice: String, done: (ok: Boolean?) -> Unit) -> Unit,
) {
    // Bound to this exact prompt as it looks: a settled, expired or replaced one, another command under it or an explanation
    // that moved it (#115) takes its half-made decision with it, so a wider answer is only ever about what it was opened on.
    val shown = look(p)
    val step = remember(shown) { mutableStateOf(ApprovalStep.First) }
    val deadline = p.approvalDeadline(estimatedMinutes)
    val now = rememberCountingDown(shown, deadline, next, elapsedMs)
    val expired by remember(now, deadline) { derivedStateOf { deadline?.expired(now.longValue) == true } }
    LaunchedEffect(place, unseen) {
        if (!unseen) {
            snapshotFlow { place.endIn(clearTo()) }.first { it }
            readToEnd.value = true
        }
    }
    // Not in the first frame, before anything is measured: a command that fits would blink.
    val unread by remember(place, readToEnd) { derivedStateOf {
        if (readToEnd.value || place.endAt == Float.MAX_VALUE || place.endIn(clearTo())) null else if (place.endAt <= viewTop()) (if (p.change != null) CHANGE_ABOVE else END_ABOVE)
        else if (p.change != null) MORE_OF_CHANGE else MORE_BELOW
    } }
    LaunchedEffect(expired) { if (expired) step.value = ApprovalStep.First }
    // #117: opening or closing the desk moves every button: for a moment only Deny works, as when another prompt comes.
    val moves = remember { Moves() }
    LaunchedEffect(moves.times) { moves.settle() }
    AfterAFailure(answer)
    // Whatever else moves the buttons (a line in the header about what waits behind, a card below that goes): Deny may be about to be tapped just where an Allow is now.
    val standing = rememberStanding()
    val outer = key(shown, desk) { rememberScrollState() } // of the full screen, where it scrolls as one
    val outerByHand = rememberByHand(outer)
    val view: (Boolean) -> Unit = { open -> if (onDesk != null) { moves.another(); onDesk(open) } }
    // What another step says comes into view (a small screen, large text).
    val stepInView = remember { BringIntoViewRequester() }
    val stepTop = with(LocalDensity.current) { Rect(0f, 0f, 1f, 48.dp.toPx()) } // taller than the screen: at least where it starts
    LaunchedEffect(moves.steps) { if (moves.steps > 0) { withFrameNanos { }; stepInView.bringIntoView(); stepInView.bringIntoView(stepTop) } }
    val haptics = LocalHapticFeedback.current
    val inTime = { deadline?.expired(elapsedMs()) != true }
    val decision = remember(answer, haptics, step, moves, standing, readToEnd, mayTap, inTime, onChoice) {
        Decision(answer, haptics, step, moves, standing, readToEnd, mayTap, inTime, onChoice)
    }
    SideEffect { place.deny = decision::deny; place.open = { view(true) } }
    val buttons: @Composable () -> Unit = {
        // Buttons of their own for each prompt as it looks: a finger already down when it changes lifts from nothing, however long it rested.
        if (!expired) key(shown) {
            ApprovalButtons(p, agentName, step.value, answer, decision, place, unread, moves.still,
                Modifier.fillMaxWidth().standsOn(standing, step.value) { if (desk) outerByHand.far else scrolled() }.bringIntoViewRequester(stepInView))
        }
    }
    if (!desk) Column(
        modifier.fillMaxWidth().standing(standing).background(T.raised, T.card).border(1.5.dp, T.askBorder, T.card).padding(14.dp).testTag("approvalCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // #117: pulled up by its header, or the button beside the countdown (for a screen reader, or a tap).
        ApprovalHeader(p, agentName, total - index, next, deadline, now.longValue, expired, signature, withDescription = true,
            modifier = if (onDesk != null) Modifier.pull(up = true) { view(true) } else Modifier,
            open = if (onDesk != null) ({ view(true) }) else null)
        p.explanation?.let { ExplanationRows(it, agentName) }
        key(shown) { Proposed(p, place) }
        buttons()
    } else ApprovalDesk(p, agentName, place, standing, outer, outerByHand, modifier, onClose = { view(false) }, onMoved = moves::another,
        header = { ApprovalHeader(p, agentName, total - index, next, deadline, now.longValue, expired, signature, withDescription = false) }, buttons = buttons)
}

/** The time by [elapsedMs], told each second while [deadline] or [next] is still to come, and at the moment it is over. */
@Composable
private fun rememberCountingDown(shown: Any, deadline: ApprovalDeadline?, next: ApprovalDeadline?, elapsedMs: () -> Long): LongState {
    val now = remember(shown, deadline) { mutableLongStateOf(elapsedMs()) }
    LaunchedEffect(now, deadline, next) {
        val end = maxOf(deadline?.atElapsedMs ?: 0, next?.atElapsedMs ?: 0)
        while (now.longValue < end) {
            delay(minOf(1000, listOfNotNull(deadline, next).map { it.atElapsedMs - now.longValue }.filter { it > 0 }.min()))
            now.longValue = elapsedMs()
        }
    }
    return now
}

private const val END_ABOVE = "The end of the command is above"
private const val CHANGE_ABOVE = "The end of the change is above"
