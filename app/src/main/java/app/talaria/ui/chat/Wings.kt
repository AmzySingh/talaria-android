package app.talaria.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.common.reduceMotion
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * VIS-14: Talaria's mark, one wing. Open: an agent works, or something waits for the owner; [folded]: nothing new, or locked. (A ring
 * is the phone fetching something.) It beats calmly while an agent works; [quiet]: open but still, only a mark. [opens]: from folded to
 * open it unfolds, once. All of it still when Android's "Remove animations" is on; Compose draws no frames off screen.
 * [size] is its width: it is exactly as high as it is drawn, so it stands level with the text beside it.
 */
@Composable
fun Wings(size: Dp = 18.dp, modifier: Modifier = Modifier, folded: Boolean = false, quiet: Boolean = false, opens: Boolean = false) {
    val still = reduceMotion()
    // Read while drawing, not composing: each frame only repaints. As far as its tip stays in the box.
    val beat = if (still || folded || quiet) null else rememberInfiniteTransition(label = "wing").animateFloat(-4f, 3f, infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "beat")
    val to = if (folded) 0f else 1f
    val open = if (opens && !still) animateFloatAsState(to, tween(WING_OPENS_MS), label = "open") else rememberUpdatedState(to)
    val gold = T.gold
    // Only a picture: the line beside it says what's going on.
    Spacer(modifier.size(size, size * (WING_HIGH / WING_WIDE)).testTag(if (folded) "wingsFolded" else "wings").drawWithCache {
        val k = this.size.width / WING_WIDE; val wing = wing(open.value, k)
        onDrawBehind { rotate(beat?.value ?: 0f, pivot = Offset(3f * k, 20f * k)) { drawPath(wing, gold) } } // about its root
    })
}

/** How long it takes to unfold, on the lock screen. */
const val WING_OPENS_MS = 220

internal const val WING_WIDE = 26f
internal const val WING_HIGH = 22f

// The two drawings, in a box of 26 x 22: where they start, then curves of three points each: the front edge to the tip (two), four feathers,
// and back to the root. The same parts in the same order, so one can turn into the other. The widget has them as pictures (widget_wings_*.xml).
private val OPEN = floatArrayOf(
    3f, 20f, 2.25f, 15.5f, 3.5f, 11.125f, 7.0625f, 7.75f, 10.625f, 4.375f, 16.5f, 2f, 25f, 1.5f, 23.5f, 5.8f, 20f, 8f, 15.5f, 8.4f, 18.5f, 8.9f, 20.5f, 8.8f, 22f, 8.2f,
    20.4f, 12f, 17f, 13.8f, 12.6f, 13.8f, 15f, 14.6f, 17f, 14.6f, 18.4f, 14f, 16f, 18f, 10f, 20f, 3f, 20f,
)
private val FOLDED = floatArrayOf(
    2f, 8f, 4f, 3.6f, 9.6f, 3.4f, 13.6f, 7.4f, 17f, 10.8f, 20.6f, 14.4f, 25f, 17.6f, 21.6f, 18.4f, 18.2f, 17.8f, 15.4f, 15.8f, 16.8f, 17.6f, 18.4f, 18.8f, 20.2f, 19.6f,
    16.4f, 20.6f, 12.8f, 19.2f, 10.4f, 16.4f, 11.2f, 18f, 12.2f, 19.2f, 13.6f, 20.2f, 7.4f, 20.4f, 1.4f, 14.6f, 2f, 8f,
)

/** The wing, [open] from 0 (folded) to 1, drawn [k] times as large. */
internal fun wing(open: Float, k: Float) = Path().apply {
    fun at(i: Int) = (FOLDED[i] + (OPEN[i] - FOLDED[i]) * open) * k
    moveTo(at(0), at(1))
    for (i in 2 until OPEN.size step 6) cubicTo(at(i), at(i + 1), at(i + 2), at(i + 3), at(i + 4), at(i + 5))
    close()
}

/** Our own words for a task that's only thinking, one every three seconds. */
val THINKING_WORDS = listOf(
    "Thinking it over", "Taking flight", "Running the errand", "Weighing it up", "Joining the dots",
    "Lacing the sandals", "Fetching", "Mulling it over", "Carrying the message", "Checking twice",
)

/** #56: the word the working line starts with while the task is only thinking (the live line says so, over a live stream); else null, and it says "Working". */
fun leadWord(s: app.talaria.run.RunUi, elapsedMs: Long, still: Boolean): String? =
    if (s.outcome == null && !s.sendFailed && !s.polling && liveLineText(s) == "Thinking…") thinkingWord(elapsedMs, still) else null

/** The word for this moment of the task: the first one while animations are off. */
fun thinkingWord(elapsedMs: Long, still: Boolean): String = if (still) THINKING_WORDS[0] else THINKING_WORDS[((elapsedMs / 3_000) % THINKING_WORDS.size).toInt()]

/** A word with a soft light passing across it, painted over the text (no new layout each frame); plain when animations are off. */
@Composable
fun ShimmerText(text: String, color: Color, modifier: Modifier = Modifier) {
    // The same text settings as the rest of the line beside it, so the two sit on one baseline.
    if (reduceMotion()) { Text(text, color = color, fontFamily = Inter, fontSize = 14.sp, modifier = modifier); return }
    val p = rememberInfiniteTransition(label = "sweep").animateFloat(-0.3f, 1.3f, infiniteRepeatable(tween(2_200, easing = LinearEasing)), label = "p")
    val light = T.gold.copy(alpha = 0.9f)
    Text(text, color = color, fontFamily = Inter, fontSize = 14.sp, modifier = modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val x = p.value * size.width; val band = size.width * 0.2f + 8f
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, light, Color.Transparent), startX = x - band, endX = x + band), blendMode = BlendMode.SrcAtop)
        })
}
