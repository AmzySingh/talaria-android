package app.talaria.ui.list

import androidx.compose.animation.core.EaseOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import app.talaria.ui.common.Movement
import app.talaria.ui.common.PlaysOn
import app.talaria.ui.common.animationsOff
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

/** The tint of an agent's button, which spreads from its middle when that agent is chosen by a tap. */
internal class FilterTint(private val still: () -> Boolean) {
    val move = Movement("tint", 180)
    val taps = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** At its beginning already when the button is first drawn as the one chosen. */
    fun tapped() { if (!still() && taps.subscriptionCount.value > 0) { move.begin(); taps.tryEmit(Unit) } }
}

@Composable
internal fun rememberFilterTint(): FilterTint {
    val ctx = LocalContext.current
    return remember { FilterTint { animationsOff(ctx) } }.also { t -> PlaysOn(t.taps, end = t.move::end) { t.move.play() } }
}

/** As `background(color, shape)`, but for the moment it spreads. */
internal fun Modifier.spreads(color: Color, shape: Shape, move: Movement): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    onDrawBehind {
        val f = EaseOut.transform(move.at)
        if (f >= 1f) drawOutline(outline, color)
        else scale(0.32f + 0.68f * f, 1f) { drawOutline(outline, color, alpha = 0.4f + 0.6f * f) }
    }
}
