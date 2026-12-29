package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.run.QuestionText
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.Ico
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * §7.7: one button per choice, or checkboxes + Submit for multi-select; its own words are typed in the message box.
 * [answeringHere]: the box is this question's now. Else a tap on the card gives it to it ([onOwnWords]).
 */
@Composable
fun QuestionCard(
    p: Prompt, agentName: String, answeringHere: Boolean,
    onAnswer: (answer: String, shown: String, done: (ok: Boolean?) -> Unit) -> Unit, onOwnWords: () -> Unit,
    version: String? = null,
    /** Its answer was begun earlier. */
    begun: Boolean = false,
    mayTap: () -> Boolean = { true },
    /** How far a finger has scrolled what the card stands in. */
    scrolled: () -> Int = { 0 },
    /** What is ticked: the screen keeps it, so a card that steps aside for an approval comes back as it was left. */
    picked: SnapshotStateMap<String, Boolean> = remember(p.id, p.generation) { mutableStateMapOf() },
    sending: Answering = remember(asked(p)) { Answering() },
    modifier: Modifier = Modifier,
) {
    val sent = sending.tapped != null
    val haptics = LocalHapticFeedback.current
    AfterAFailure(sending)
    val standing = rememberStanding() // Skip comes once the agent's version is known, and the line for own words goes: neither may take a tap meant for what stood there
    val may = { mayTap() && !sending.moved && sending.tapped == null && standing.mayTap() }
    val tapped by rememberUpdatedState(mayTap); val ownWords by rememberUpdatedState(onOwnWords)
    val send: (String, String, String) -> Unit = { what, answer, shown -> if (sending.tap(what, haptics)) onAnswer(answer, shown) { ok -> sending.done(ok) } }
    Column(
        modifier.fillMaxWidth().standing(standing).background(T.raised, T.card).border(1.dp, T.logRule, T.card)
            .pointerInput(answeringHere) { if (!answeringHere) detectTapGestures { if (tapped()) ownWords() } } // for a finger; TalkBack has the line below
            .padding(14.dp).testTag("questionCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("$agentName is asking".uppercase(), color = T.text3, fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.72.sp, modifier = Modifier.semantics { heading() })
            Text(QuestionText.question(p), color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        if (sending.failed != null) NotReached("Your answer", agentName)
        p.choices.forEachIndexed { i, c ->
            val on = picked[c] == true
            ChoiceRow(p, i, on, sending, Modifier.standsOn(standing, "choice-$i", scrolled)) { label ->
                if (!may()) return@ChoiceRow
                if (p.multiSelect) picked[c] = !on else send("choice-$i", c, label)
            }
        }
        if (p.multiSelect && p.choices.isNotEmpty()) {
            PillButton(if (sending.tapped == "submit") "Sending…" else "Submit", onClick = submit@{
                if (!may()) return@submit
                val on = p.choices.indices.filter { picked[p.choices[it]] == true }
                send("submit", QuestionText.several(on.map { p.choices[it] }), on.joinToString(", ") { QuestionText.choice(p, it).first })
            },
                filled = true, fill = T.gold, enabled = !sent && picked.values.any { it }, modifier = Modifier.standsOn(standing, "submit", scrolled).testTag("submitAnswer"))
        }
        // The box says itself that it is the answer. This is for when it still holds something else, or isn't there.
        if (!answeringHere) QuietLine(if (begun) "Go on with your answer" else "Type your own answer", T.text2, Modifier.testTag("ownWords")) { if (mayTap()) onOwnWords() }
        // Only where an empty answer is known to mean "skipped". The agent then carries on without an answer.
        if (QuestionText.canSkip(p, version)) QuietLine(if (sending.tapped == "skip") "Sending…" else "Skip, let $agentName decide", T.text3, Modifier.standsOn(standing, "skip", scrolled).waits(sending, "skip").testTag("skipQuestion"), enabled = !sent) { if (may()) send("skip", "", "") }
    }
}

/** The choice at [i]: a button, or a box to tick, which is [on]. */
@Composable
private fun ChoiceRow(p: Prompt, i: Int, on: Boolean, sending: Answering, stands: Modifier, onTap: (label: String) -> Unit) {
    val (label, recommended) = QuestionText.choice(p, i)
    Row(
        Modifier.fillMaxWidth().then(stands).waits(sending, "choice-$i").heightIn(min = 44.dp).clip(T.small).background(if (on) T.goldTint else T.surface)
            .border(1.dp, if (on) T.gold else T.lineTap, T.small)
            .clickable(enabled = sending.tapped == null, role = if (p.multiSelect) Role.Checkbox else Role.Button) { onTap(label) }
            .then(if (p.multiSelect) Modifier.semantics { toggleableState = ToggleableState(on) } else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (p.multiSelect) {
            Box(
                Modifier.size(18.dp).border(1.5.dp, if (on) T.gold else T.text3, RoundedCornerShape(4.dp)).background(if (on) T.gold else Color.Transparent, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (on) StrokeIcon(Ico.check, T.onGold, 13.dp)
            }
        }
        ButtonRow(Modifier.weight(1f), 8.dp) {
            Text(label, color = T.text, fontFamily = Inter, fontSize = 14.5.sp)
            if (recommended) Text("Recommended", color = T.text2, fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.border(1.dp, T.line, T.chip).padding(horizontal = 8.dp, vertical = 1.dp).testTag("recommended"))
        }
        if (sending.tapped == "choice-$i") OnItsWay("choice", T.text2)
    }
}

/** A choice that is only words, with a whole finger's room. */
@Composable
private fun QuietLine(text: String, color: Color, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) = Text(text, color = color, fontFamily = Inter, fontSize = 14.sp,
    modifier = modifier.heightIn(min = 48.dp).clip(T.small).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 6.dp).wrapContentHeight())
