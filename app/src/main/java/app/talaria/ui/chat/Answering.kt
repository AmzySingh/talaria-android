package app.talaria.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.run.RunTracker
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.Spinner
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay

// #191: what became of the answer that was tapped, in one place for every layout of a prompt's buttons.

/**
 * [tapped]: the button whose answer is on its way: it says so, and the others wait. [failed]: the one that may not have arrived:
 * that stays said until the prompt ends, and every button works again. One for each exact prompt ([asked]), kept by the chat:
 * the card and the desk show the same, and it is there after another screen.
 */
class Answering(onItsWay: String? = null) {
    var tapped by mutableStateOf(onItsWay)
        private set
    var failed by mutableStateOf<String?>(null)
        private set
    /** The line about a failure has just moved the buttons: for a moment only Deny works, as whenever they move. */
    var moved by mutableStateOf(false)
        internal set

    /** False: another answer is on its way (tapped in the same frame, say), so this one must not be sent. */
    fun tap(what: String, haptics: HapticFeedback): Boolean {
        if (tapped != null) return false
        tapped = what; haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); return true
    }
    /**
     * [ok]: taken, or the prompt was over: it goes, and this with it (should it still be there after all, its buttons work).
     * Null: never sent, as another answer is still on its way; a line about that one stays.
     */
    fun done(ok: Boolean?) { if (ok == false) { failed = tapped; moved = true }; tapped = null }
}

/** The exact prompt an answer is for: another one, or another command or file change under it, starts afresh. */
internal fun asked(p: Prompt): List<Any?> = listOf(p.id, p.generation, p.command, p.change)

/** The button an answer on its way was tapped on, for a screen that opens meanwhile; own words have none, and every button waits for them. */
internal fun buttonOf(p: Prompt, answer: String): String = when {
    p.kind == Prompt.Kind.Approval -> answer
    answer.isEmpty() -> "skip"
    p.multiSelect -> "submit"
    else -> p.choices.indexOf(answer).let { if (it >= 0) "choice-$it" else "ownWords" }
}

/**
 * Sends an answer and says what came of it, in the app's own scope ([app]): another screen over the chat neither ends it nor makes
 * it look failed. Back in the chat it still says "Allowing…", or what became of it. Started at once (UNDISPATCHED): a screen that
 * goes in the very frame of the tap would else leave the buttons waiting for ever.
 */
internal suspend fun told(app: CoroutineScope, done: (ok: Boolean?) -> Unit, send: suspend () -> RunTracker.Result): RunTracker.Result = app.async(start = CoroutineStart.UNDISPATCHED) {
    var ok: Boolean? = false
    try { send().also { ok = when (it) { RunTracker.Result.Failed -> false; RunTracker.Result.Busy -> null; else -> true } } } finally { done(ok) }
}.await()

/** Felt as something else than the tick of a Deny that arrived (VIS-12). Not a long press: on Android 10 a Deny is felt as one. */
@Composable
internal fun AfterAFailure(a: Answering) {
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(a, a.moved) { if (a.moved) { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); delay(NEXT_PROMPT_MS); a.moved = false } }
}

/** The other buttons step back while one answer is on its way. */
internal fun Modifier.waits(a: Answering, what: String) = alpha(if (a.tapped == null || a.tapped == what) 1f else 0.45f)

/** In the tapped button, at once. */
@Composable
internal fun OnItsWay(what: String, color: Color) = ButtonRow(gap = 8.dp) {
    Box(Modifier.heightIn(min = 20.dp), contentAlignment = Alignment.Center) { Spinner(color, 14.dp) }
    Text(when (what) { "deny" -> "Denying…"; "once", "session", "always" -> "Allowing…"; else -> "Sending…" }, color = color, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.testTag("onItsWay").semantics { liveRegion = LiveRegionMode.Polite })
}

/** Never "not sent": the agent may have it. It takes one answer, so tapping again is safe. */
@Composable
internal fun NotReached(what: String, agentName: String) = Text("$what may not have reached $agentName. Tap again: it can't count twice.", style = cardBody.copy(color = T.fail),
    modifier = Modifier.fillMaxWidth().testTag("answerFailed").semantics { liveRegion = LiveRegionMode.Polite })

/** What a prompt looks like on screen, for the pause before its buttons work: another one, or the same one moved. */
internal fun look(p: Prompt): List<Any?> = listOf(p.id, p.generation, p.command, p.description, p.choices, p.explanation != null, p.change)

internal const val NEXT_PROMPT_MS = 600L
