package app.talaria.ui.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.talaria.run.Conn
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.common.reduceMotion
import app.talaria.ui.theme.T

/** 0.0.3, the light on the message box's edge. [Quiet]: soft, nothing runs. [Working]: bright, an agent works in this chat. [Answering]: the box answers a question: plain and solid, no light. */
internal enum class BoxEdge { Quiet, Working, Answering }

/** An agent works in this chat now, as far as the phone knows: nothing waits for the owner, it isn't stopping, and the connection is there. */
internal fun atWork(s: RunUi?): Boolean = s != null && s.phase == RunPhase.Running && s.outcome == null && s.prompts.isEmpty() && s.error == null &&
    !s.stopping && !s.lost && !s.parked && s.conn != Conn.Reconnecting

/**
 * The message box's ground, its edge and the faint halo around it, behind what is in the box. Drawn in the room there is: it takes none,
 * and no taps. The halo ends [above] and [below] it, where the box's margin does: it never lies on a card there. The light goes round only while [moves]; then each frame only draws this again (a layer of its own), nothing is
 * composed or laid out, and still it asks for no frames at all.
 */
@Composable
internal fun EdgeOfBox(edge: BoxEdge, moves: Boolean, radius: Dp, modifier: Modifier = Modifier, above: Dp = HALO, below: Dp = HALO) {
    val turn = if (edge == BoxEdge.Working && moves && !reduceMotion())
        rememberInfiniteTransition(label = "edge").animateFloat(0f, 360f, infiniteRepeatable(tween(TURN_MS, easing = LinearEasing)), label = "turn") else null
    Spacer(modifier.testTag("boxEdge").clearAndSetSemantics { }.graphicsLayer { }.drawWithCache {
        val ground = T.surface2
        if (edge == BoxEdge.Answering) { val gold = SolidColor(T.gold); return@drawWithCache onDrawBehind { box(ground, gold, 2.dp.toPx(), radius.toPx()) } }
        val (deep, mid, plain, bright) = T.glow
        val works = edge == BoxEdge.Working
        val light = if (works) Brush.sweepGradient(listOf(deep, mid, plain, bright, plain, mid, deep)) else Brush.horizontalGradient(0f to deep, 0.35f to mid, 1f to plain)
        val strength = (if (works) HALO_WORKING else HALO_QUIET) * if (T.palette.light) 0.6f else 1f
        val middle = Offset(size.width / 2, size.height / 2)
        onDrawBehind {
            // Read here and nowhere else. The box is wide and low: turned with the light it would leave its place, so only the light turns.
            if (works) (light as ShaderBrush).transform = Matrix().apply { translate(middle.x, middle.y); rotateZ(START + (turn?.value ?: 0f)); translate(-middle.x, -middle.y) }
            halo(light, strength, radius.toPx(), above.toPx(), below.toPx())
            box(ground, light, 1.75.dp.toPx(), radius.toPx())
        }
    })
}

private fun DrawScope.box(ground: androidx.compose.ui.graphics.Color, edge: Brush, wide: Float, radius: Float) {
    drawRoundRect(ground, cornerRadius = CornerRadius(radius))
    drawRoundRect(edge, Offset(wide / 2, wide / 2), Size(size.width - wide, size.height - wide), CornerRadius(radius - wide / 2), style = Stroke(wide))
}

/** Layers of light laid over each other, each reaching a little less far out: soft without a blur, which needs Android 12. Gone where the box's margin ends,
 *  so on each side as far as there is room. The box covers what is under it; nearly all of that isn't even painted. */
private fun DrawScope.halo(light: Brush, strength: Float, radius: Float, above: Float, below: Float) {
    val beside = HALO.toPx(); val inside = radius * 0.3f // so far in, even its round corners cover all
    clipRect(inside, inside, size.width - inside, size.height - inside, ClipOp.Difference) {
        for (i in 1..RINGS) {
            val far = (i / RINGS.toFloat()).let { it * it }; val x = beside * far; val top = above * far; val low = below * far
            drawRoundRect(light, Offset(-x, -top), Size(size.width + 2 * x, size.height + top + low), CornerRadius(radius + x, radius + (top + low) / 2), alpha = strength / RINGS)
        }
    }
}

/** Once round. */
internal const val TURN_MS = 4_000
/** Where the light stands when it doesn't move: its brightest at the lower left, as drawn. */
private const val START = -25f
internal val HALO = 12.dp
private const val RINGS = 10
private const val HALO_WORKING = 0.6f
private const val HALO_QUIET = 0.24f
