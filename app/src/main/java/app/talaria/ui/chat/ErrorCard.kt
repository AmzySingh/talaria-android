package app.talaria.ui.chat

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.Tailscale
import app.talaria.run.Failure
import app.talaria.run.ModelLimit
import app.talaria.run.RunError
import app.talaria.run.Why
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.Ico
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** §7.11: plain words and one fix. Raw codes never appear. [steps]: done before it failed ([app.talaria.run.finishedSteps]), of a question the agent has in its history; [placed] false: whether it has isn't known yet, so there is no button. [waiting]: a prompt is open, so the agent isn't working. [limit]: what the agent reports about the model's limit, if anything. [onFix] does what [fixFor] says; null hides the button. */
@Composable
fun ErrorCard(e: RunError, agentName: String, limit: ModelLimit? = null, accepted: Boolean = true, maybe: Boolean = true, pictures: Boolean = false, waiting: Boolean = false, steps: Int = 0, placed: Boolean = true,
    /** A message that didn't go out ([accepted] false): sends it again, under the same key (null: too long ago to be sure), and puts it back in the box. */
    again: (() -> Unit)? = null, putBack: (() -> Unit)? = null, onFix: ((Fix) -> Unit)?) {
    val ctx = LocalContext.current
    val offline = remember(e) { e == RunError.Unreachable && phoneOffline(ctx) }
    val noTailscale = remember(e) { e == RunError.Unreachable && !offline && Tailscale.off(ctx) }
    val toaster = LocalToaster.current
    // A picture a provider refuses comes back with every later message of the chat. Nobody can say that it was the picture, or that it was seen.
    val maybePicture = pictures && e is RunError.Failed && (e.why == Why.Unknown || e.why == Why.Refused)
    val goOn = if (steps > 0 && accepted && !maybePicture) fixAfterSteps(e, limit) else null
    val (named, usual) = errorWords(e, agentName, limit, offline, noTailscale)
    val words = if (goOn == null) usual else when ((e as RunError.Failed).why) { // "send it again" would be the whole request
        Why.PerMinute -> "Wait a minute, then continue."
        Why.SignIn -> "Sign in again on $agentName, then continue."
        Why.Compressing -> "Wait a moment, then continue."
        else -> usual
    }
    val title = if (e == RunError.NotSent && maybe) "It may have arrived." else named
    // What became of the message, never "it keeps working" about a task the agent may not even have.
    val kept = listOfNotNull("It may have arrived.".takeIf { maybe && title != it }, if (!maybe) "Your message is kept here." else if (again != null) "Trying again can't send it twice." else "Check the chat.").joinToString(" ")
    val body = if (!accepted) (if (e == RunError.Unreachable || e == RunError.NotSent) kept else listOfNotNull(words, kept).joinToString(" "))
        else if (e == RunError.Unreachable && waiting) "$agentName was waiting for you when the connection dropped." else words
    val fix = if (maybePicture) Fix.NewChat else if (goOn != null) goOn.takeIf { placed } ?: Fix.None else fixFor(e, limit)
    // One place for each thing a message that didn't go out can do: sending it again is [again]'s button, whatever else helps.
    val resends = !accepted && (fix == Fix.Retry || fix == Fix.SendAgain || fix == Fix.None)
    // What the service itself said, cleaned (Failure.plain), so the owner can see it (not where it already is the body, or when redundant).
    val said = (e as? RunError.Failed)?.takeUnless { it.why == Why.Compressing }?.reason?.let { Failure.plain(it) }?.takeIf { it != body && it != title }
    val calm = e is RunError.Compressing; val edge = if (calm) T.lineTap else T.errorTap // its buttons'
    Column(
        Modifier.fillMaxWidth()
            .background(if (calm) T.surface else T.errorBg, T.card)
            .border(1.dp, if (calm) T.lineStrong else T.errorBorder, T.card)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(if (calm) "compressingCard" else "errorCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (calm) Box(Modifier.padding(top = 3.dp)) { Spinner(T.gold, 16.dp) }
            else StrokeIcon(Ico.alert, T.fail, 18.dp, Modifier.padding(top = 2.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (maybePicture) Text("It may be the picture: it goes along again with every message in this chat. A new chat without it gets around that.", color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                if (body != null) Text(body, color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                if (said != null) Text(said, color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 2.dp).testTag("errorSaid"))
                if (goOn != null) Text(if (steps == 1) "1 step was finished before this. It isn't undone." else "$steps steps were finished before this. They aren't undone.", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("stepsDone"))
            }
        }
        if (noTailscale || again != null || putBack != null || (onFix != null && fix != Fix.None)) ButtonRow(gap = 8.dp) {
            if (noTailscale) PillButton(Tailscale.OPEN, { Tailscale.openOr(ctx, toaster) }, filled = true, modifier = Modifier.testTag("openTailscale"))
            if (onFix != null && fix != Fix.None && !resends)
                PillButton(
                    fix.label,
                    { onFix(fix) },
                    border = edge,
                    height = 48.dp,
                    modifier = Modifier
                        .testTag(if (fix == Fix.Cancel) "cancelRetry" else "fix")
                        .then(if (fix == Fix.Cancel) Modifier.semantics { contentDescription = "Cancel automatic retry" } else Modifier),
                )
            if (again != null) PillButton("Try again", again, border = edge, height = 48.dp, modifier = Modifier.testTag(if (resends) "fix" else "sendAgain"))
            if (putBack != null) PillButton("Put it back in the box", putBack, border = edge, height = 48.dp, modifier = Modifier.testTag("takeBack"))
        }
    }
}

/** No network at all: the only case the phone can be sure of. */
private fun phoneOffline(ctx: Context): Boolean =
    runCatching { ctx.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null }.getOrDefault(false)
