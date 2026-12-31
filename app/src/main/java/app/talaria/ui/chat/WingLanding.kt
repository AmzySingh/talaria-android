package app.talaria.ui.chat

import androidx.compose.animation.core.EaseOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.dp
import app.talaria.run.Moment
import app.talaria.run.Moments
import app.talaria.ui.common.Movement
import app.talaria.ui.common.PlaysOn
import app.talaria.ui.theme.T
import kotlinx.coroutines.flow.filterIsInstance

/** The wing that lands beside "Sent" as the agent takes a message: which task's, and how far it is. */
internal class WingLanding { val move = Movement("wing", 320); var task: String? = null }

/** Null: nothing is being sent here. */
internal val LocalWingLanding = staticCompositionLocalOf<WingLanding?> { null }

/** Belongs to the whole chat: a fast agent takes a message before its row is first drawn. [away]: the chat is out of sight. */
@Composable
internal fun rememberWingLanding(moments: Moments, away: Boolean): WingLanding {
    val wing = remember { WingLanding() }
    val taken = remember(moments) { moments.now.filterIsInstance<Moment.Accepted>() }
    PlaysOn(taken.takeIf { !away }) { wing.task = it.task; wing.move.play() }
    return wing
}

/** For the "Sent" line of [task]'s message: drawn in the empty space before it, if there is enough. */
@Composable
internal fun wingLandsBeside(task: String): Modifier {
    val landing = LocalWingLanding.current ?: return Modifier
    val ink = T.text3
    // One and the same while the reply below it grows: nothing of this line is drawn again for that.
    return remember(landing, task, ink) { landsBeside(landing, task, ink) }
}

private fun landsBeside(landing: WingLanding, task: String, ink: Color): Modifier {
    var room = 0f
    return Modifier.onPlaced { room = it.positionInParent().x }.drawWithCache {
        val wide = WIDE.toPx()
        val k = wide / WING_WIDE
        val high = WING_HIGH * k
        val wing = wing(1f, k)
        onDrawBehind {
            val at = landing.move.at
            if (at >= 1f || landing.task != task || room < (WIDE + GAP + FROM_LEFT).toPx()) return@onDrawBehind
            // It glides down until 55 % of the time, then fades where it is.
            val down = EaseOut.transform((at / DOWN).coerceAtMost(1f))
            val gone = EaseOut.transform(((at - DOWN) / (1 - DOWN)).coerceAtLeast(0f))
            translate(-wide - GAP.toPx() - FROM_LEFT.toPx() * (1 - down), (size.height - high) / 2 - FROM_ABOVE.toPx() * (1 - down)) {
                drawPath(wing, ink, alpha = if (at < DOWN) 0.25f + 0.75f * down else 1 - gone)
            }
        }
    }
}

private const val DOWN = 0.55f
private val WIDE = 18.dp
private val GAP = 6.dp
private val FROM_LEFT = 7.dp
private val FROM_ABOVE = 6.dp
