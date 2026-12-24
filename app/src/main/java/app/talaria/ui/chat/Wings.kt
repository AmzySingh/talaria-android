package app.talaria.ui.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.common.reduceMotion
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * #56, "Little wings" (the owner's choice, mock-up in docs/design/working-anim.html): small gold wings flap while a task works
 * (Talaria are Hermes's winged sandals). Still when Android's "Remove animations" is on; Compose draws no frames off screen.
 * [folded]: nothing works, as the widget draws it (VIS-4). [quiet]: open but still, only a mark.
 */
@Composable
fun Wings(size: Dp = 18.dp, modifier: Modifier = Modifier, folded: Boolean = false, quiet: Boolean = false) {
    val still = reduceMotion() || folded || quiet
    // Read while drawing, not composing: each frame only repaints.
    val flap = if (still) null else rememberInfiniteTransition(label = "wings").animateFloat(0f, 1f, infiniteRepeatable(tween(450, easing = LinearEasing), RepeatMode.Reverse), label = "flap")
    val left = T.gold
    val right = T.gold.copy(alpha = 0.85f)
    // Only a picture: the line beside it says what's going on.
    Canvas(modifier.size(size).testTag(if (folded) "wingsFolded" else "wings")) {
        val f = flap?.value ?: 0.5f
        // The mock-up's 26 × 22 box, scaled to fit; the wings turn about their root (13, 14).
        val k = minOf(this.size.width / 26f, this.size.height / 22f)
        if (folded) scale(k, k, pivot = Offset.Zero) {
            rotate(34f, pivot = Offset(13f, 14f)) { drawPath(wing(left = true), left) }
            rotate(-34f, pivot = Offset(13f, 14f)) { drawPath(wing(left = false), right) }
        } else scale(k, k, pivot = Offset.Zero) {
            translate(top = 1f - 3f * f) {
                rotate(8f - 30f * f, pivot = Offset(13f, 14f)) { drawPath(wing(left = true), left) }
                rotate(-8f + 30f * f, pivot = Offset(13f, 14f)) { drawPath(wing(left = false), right) }
            }
        }
    }
}

private fun wing(left: Boolean) = Path().apply {
    // M13 14 C8 13 3 10 1 4 C5 6 8 6 10 5 C9 8 11 11 13 14Z, mirrored for the right wing.
    fun x(v: Float) = if (left) v else 26f - v
    moveTo(13f, 14f)
    cubicTo(x(8f), 13f, x(3f), 10f, x(1f), 4f)
    cubicTo(x(5f), 6f, x(8f), 6f, x(10f), 5f)
    cubicTo(x(9f), 8f, x(11f), 11f, 13f, 14f)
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
