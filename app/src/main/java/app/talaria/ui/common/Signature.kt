package app.talaria.ui.common

// #117: each agent's signature, a small single-colour shape drawn in code, so the destination is known before its name is read.

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.talaria.data.AgentConfig
import kotlin.math.cos
import kotlin.math.sin

/** The family of marks. Order matters: an id's mark is picked by position, so new ones only ever go at the end. */
enum class Mark { Diamond, Triangle, Square, Hexagon, Bars, Chevron, Plus, Arch }

object Signatures {
    /** The mark an agent's id asks for: the same on every start and every version (String.hashCode is fixed by the language). */
    fun preferred(id: String): Mark = Mark.entries[Math.floorMod(id.hashCode(), Mark.entries.size)]

    /**
     * Each agent's mark, in the order the agents were added: the first to want a mark keeps it, a later one takes the next
     * free one, so adding an agent never changes another's. With more agents than marks, marks repeat.
     */
    fun of(agents: List<AgentConfig>): Map<String, Mark> {
        val taken = mutableSetOf<Mark>()
        return agents.associate { a ->
            val want = preferred(a.id).ordinal
            val mark = Mark.entries.indices.map { Mark.entries[(want + it) % Mark.entries.size] }.firstOrNull { it !in taken } ?: Mark.entries[want]
            taken += mark
            a.id to mark
        }
    }
}

/** An agent's mark in one colour. Screen readers skip it: the agent's name beside it is read. */
@Composable
fun Signature(mark: Mark?, color: Color, size: Dp = 12.dp, modifier: Modifier = Modifier) {
    if (mark == null) return
    Canvas(modifier.size(size).testTag("mark-${mark.name}").semantics { hideFromAccessibility() }) { draw(mark, color) }
}

private fun DrawScope.draw(mark: Mark, color: Color) {
    val s = size.minDimension
    val o = Offset((size.width - s) / 2, (size.height - s) / 2)
    fun p(x: Float, y: Float) = Offset(o.x + x * s, o.y + y * s)
    fun shape(pts: List<Offset>) = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close() }
    val line = Stroke(width = s * 0.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (mark) {
        Mark.Diamond -> drawPath(shape(listOf(p(.5f, 0f), p(1f, .5f), p(.5f, 1f), p(0f, .5f))), color)
        Mark.Triangle -> drawPath(shape(listOf(p(.5f, .06f), p(1f, .94f), p(0f, .94f))), color)
        Mark.Square -> drawRect(color, p(.1f, .1f), Size(s * .8f, s * .8f))
        Mark.Hexagon -> drawPath(shape(List(6) { i -> val a = Math.toRadians(60.0 * i - 90).toFloat(); p(.5f + .5f * cos(a), .5f + .5f * sin(a)) }), color)
        Mark.Bars -> listOf(.1f to .45f, .4f to 0f, .7f to .25f).forEach { (x, top) -> drawRect(color, p(x, top), Size(s * .2f, s * (1f - top))) }
        Mark.Chevron -> drawPath(Path().apply { val a = p(.12f, .72f); val b = p(.5f, .3f); val c = p(.88f, .72f); moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y) }, color, style = line)
        Mark.Plus -> { drawRect(color, p(.38f, 0f), Size(s * .24f, s)); drawRect(color, p(0f, .38f), Size(s, s * .24f)) }
        Mark.Arch -> drawArc(color, 180f, 180f, useCenter = true, topLeft = p(0f, .25f), size = Size(s, s))
    }
}
