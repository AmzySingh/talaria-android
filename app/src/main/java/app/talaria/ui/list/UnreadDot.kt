package app.talaria.ui.list

import androidx.compose.animation.core.EaseOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.talaria.run.Moment
import app.talaria.run.Moments
import app.talaria.ui.common.Dot
import app.talaria.ui.common.Movement
import app.talaria.ui.common.PlaysOn
import app.talaria.ui.theme.T
import kotlinx.coroutines.flow.filter

/**
 * One ring round the dot of the chat with this [key], as a task in it ends with a new answer while its row is on the screen.
 * Belongs to the row: it is there before the dot is.
 */
@Composable
internal fun rememberRipple(moments: Moments, key: String): Movement {
    val ring = remember(key) { Movement("ripple", 340) }
    PlaysOn(remember(moments, key) { moments.now.filter { it is Moment.Answered && it.chat == key } }) { ring.play() }
    return ring
}

/** Something in this chat waits to be read. The [ring] is only drawn: it takes no room. */
@Composable
internal fun UnreadDot(ring: Movement) {
    val gold = T.gold
    Dot(gold, 8.dp, Modifier.drawBehind {
        val at = ring.at
        if (at < 1f) EaseOut.transform(at).let { f ->
            val wide = 0.35f + 0.65f * f
            drawCircle(gold, radius = RING.toPx() * wide, alpha = 0.95f * (1 - f), style = Stroke(1.5.dp.toPx() * wide))
        }
    }.semantics { contentDescription = "Unread" })
}

/** From the middle of the dot to the middle of the ring's line, at its widest. */
private val RING = 12.25.dp
