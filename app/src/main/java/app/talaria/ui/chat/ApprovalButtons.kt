package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.run.ApprovalKind
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay

/** #192: what an approval's buttons are about: this once ([First]), the kind it was flagged as ([Wider]), or that kind for good ([Always]). */
internal enum class ApprovalStep { First, Wider, Always }

/**
 * How often the card moved its buttons itself: opened on the desk or closed, another step, pinned or in one column. For a moment after it only Deny
 * works, and that moment ends only for the last move: one that was running already never lets a newer one's buttons work.
 */
internal class Moves {
    var times by mutableIntStateOf(0); private set
    /** Of those, the ones to another step. */
    var steps by mutableIntStateOf(0); private set
    private var settled by mutableIntStateOf(0)
    val still get() = settled == times

    fun another() { times++ }
    fun anotherStep() { times++; steps++ }
    suspend fun settle() {
        val m = times
        if (m > 0) delay(NEXT_PROMPT_MS)
        settled = m
    }
}

/** What a tap on each of an approval's buttons does, and whether it counts: an Allow only under every rule of the card, Deny while no answer is on its way. */
internal class Decision(
    private val answer: Answering, private val haptics: HapticFeedback, private val step: MutableState<ApprovalStep>, private val moves: Moves, private val standing: Standing,
    private val readToEnd: State<Boolean>, private val mayTap: () -> Boolean, private val inTime: () -> Boolean,
    private val send: (choice: String, done: (ok: Boolean?) -> Unit) -> Unit,
) {
    private fun free() = answer.tapped == null && inTime()
    private fun may() = free() && mayTap() && moves.still && !answer.moved && standing.mayTap()
    /** Another step swaps the buttons, so it gets that pause too, from the tap itself: no frame goes by with a new Allow working. */
    private fun go(to: ApprovalStep) { moves.anotherStep(); step.value = to }
    private fun choose(choice: String) {
        if (answer.tap(choice, haptics)) send(choice) { ok ->
            answer.done(ok)
            if (ok != true && step.value == ApprovalStep.Always) go(ApprovalStep.Wider)
        }
    }

    fun deny() { if (free()) choose("deny") }
    /** An Allow counts only in the step it stands in. */
    fun allow(choice: String, at: ApprovalStep) { if (may() && readToEnd.value && step.value == at) choose(choice) }
    /** To the wider choices. */
    fun wider() { if (may()) go(ApprovalStep.Wider) }
    /** To the question whether it is really meant for good. */
    fun always() { if (may() && readToEnd.value && step.value == ApprovalStep.Wider) go(ApprovalStep.Always) }
    fun back(to: ApprovalStep) { if (answer.tapped == null) go(to) }
}

/** The buttons of one [step], and what stands over them. [unread]: why no Allow works yet; [still]: they haven't just moved. */
@Composable
internal fun ApprovalButtons(
    p: Prompt, agentName: String, step: ApprovalStep, answer: Answering, decision: Decision, place: InView, unread: String?, still: Boolean, modifier: Modifier,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    DisposableEffect(place) { onDispose { place.buttons = null } }
    val kind = remember(p.command, p.description) { ApprovalKind.of(p.command, p.description) }
    answer.failed?.let { NotReached("Your “${approvalLabel(it, step, agentName)}”", agentName) }
    // Only what Hermes offers has a button (it refuses the rest). A choice Talaria doesn't know has none: it couldn't say what it allows.
    @Composable fun Deny(m: Modifier) { if ("deny" in p.choices) AnswerButton("deny", "Deny", answer, m, color = T.fail) { decision.deny() } }
    @Composable fun Back(to: ApprovalStep, m: Modifier) = AnswerButton("back", "Back", answer, m, tag = "stepBack") { decision.back(to) }
    when (step) {
        ApprovalStep.First -> {
            // Both as tall as the taller one (large text): with Deny whole in view, the strip isn't over it for the other's sake.
            Row(Modifier.buttonsOf(place).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if ("once" in p.choices) AnswerButton("once", "Allow once", answer, Modifier.weight(1f).fillMaxHeight(), primary = true, unread = unread) { decision.allow("once", ApprovalStep.First) }
                Deny(Modifier.weight(1f).fillMaxHeight())
            }
            if (WIDER.any { it in p.choices }) StopAsking(answer) { decision.wider() }
        }
        ApprovalStep.Wider -> {
            StepSays(buildAnnotatedString { append(kind.flagged); if (kind.named) append(kindOf(p)) }, kind.allows(agentName), Modifier.buttonsOf(place, 48).testTag("widerSays"))
            if ("session" in p.choices) AnswerButton("session", "In this chat only", answer, Modifier.fillMaxWidth(), unread = unread) { decision.allow("session", ApprovalStep.Wider) }
            if ("always" in p.choices) AnswerButton("always", alwaysLabel(agentName), answer, Modifier.fillMaxWidth(), unread = unread) { decision.always() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Back(ApprovalStep.First, Modifier.weight(1f))
                Deny(Modifier.weight(1f))
            }
        }
        ApprovalStep.Always -> {
            StepSays(AnnotatedString(kind.always(agentName)), "Talaria can't undo this. It has to be changed on $agentName itself.", Modifier.buttonsOf(place, 48).testTag("alwaysConfirm"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Back(ApprovalStep.Wider, Modifier.weight(1f))
                AnswerButton("always", "Yes, always allow", answer, Modifier.weight(1f), primary = true, enabled = still, unread = unread, tag = "confirmAlways") { decision.allow("always", ApprovalStep.Always) }
            }
            Deny(Modifier.fillMaxWidth()) // not in the picture: Deny is one tap away in every step, and the bottom right stays Deny
        }
    }
}

/** One of an approval's buttons: [what] it answers (or "back"). While that is on its way it says so, and the others wait (#191). */
@Composable
internal fun AnswerButton(
    what: String, label: String, answer: Answering, modifier: Modifier, primary: Boolean = false, color: Color = T.text, enabled: Boolean = true,
    /** The command's end hasn't been on screen, so it doesn't work, and says why. */
    unread: String? = null,
    tag: String = "choice-$what", onClick: () -> Unit,
) = Box(
    modifier.waits(answer, what).then(if (unread != null) Modifier.alpha(0.45f).semantics { stateDescription = unread } else Modifier).heightIn(min = 48.dp).clip(T.small)
        .then(if (primary) Modifier.background(T.gold) else Modifier.border(1.dp, T.lineTap, T.small))
        .clickable(enabled = enabled && unread == null && answer.tapped == null, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 2.dp).testTag(tag),
    contentAlignment = Alignment.Center,
) {
    val ink = if (primary) T.onGold else color
    if (answer.tapped == what) OnItsWay(what, ink)
    else Text(label, fontFamily = Inter, fontSize = 14.sp, fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal, color = ink, textAlign = TextAlign.Center)
}

/** The quiet way to the wider choices. It allows nothing itself; a wider answer still on its way after the card was drawn again says so here. */
@Composable
private fun StopAsking(answer: Answering, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().waits(answer, answer.tapped?.takeIf { it in WIDER } ?: "stopAsking").heightIn(min = 48.dp).clip(T.small)
        .clickable(enabled = answer.tapped == null, role = Role.Button, onClickLabel = "See what that would allow", onClick = onOpen).padding(horizontal = 8.dp).testTag("stopAsking"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
) {
    answer.tapped?.takeIf { it in WIDER }?.let { OnItsWay(it, T.text2) } ?: run {
        Text(STOP_ASKING, fontFamily = Inter, fontSize = 14.sp, color = T.text2, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false))
        StrokeIcon(Ico.chevronDown, T.text2, 14.dp)
    }
}

/** What the buttons under it would allow. One stop for a screen reader, said when it opens. A very long kind ends in "…": the whole of it stands at the top of the card. */
@Composable
private fun StepSays(title: AnnotatedString, body: String, modifier: Modifier) = Column(
    Modifier.fillMaxWidth().background(T.goldTint, T.small).border(1.dp, T.goldBorder, T.small).padding(12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.then(modifier),
    verticalArrangement = Arrangement.spacedBy(2.dp),
) {
    Text(title, style = cardBody.copy(color = T.text, fontWeight = FontWeight.SemiBold), maxLines = 8, overflow = TextOverflow.Ellipsis)
    Text(body, style = cardBody.copy(color = T.text))
}

/** The answers that let more through than this one command. */
private val WIDER = listOf("session", "always")

/** For the line that says an answer may not have arrived: the words on its button, or on the one that leads to it from this [step]. */
private fun approvalLabel(choice: String, step: ApprovalStep, agentName: String) = when {
    choice in WIDER && step == ApprovalStep.First -> STOP_ASKING
    choice == "always" -> if (step == ApprovalStep.Always) "Yes, always allow" else alwaysLabel(agentName)
    choice == "session" -> "In this chat only"
    choice == "once" -> "Allow once"
    else -> "Deny"
}
private const val STOP_ASKING = "Stop asking about this kind"
private fun alwaysLabel(agentName: String) = "Always, everywhere on $agentName"
