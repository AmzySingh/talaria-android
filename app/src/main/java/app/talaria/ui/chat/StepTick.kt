package app.talaria.ui.chat

import androidx.compose.animation.core.EaseOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import app.talaria.run.LogItem
import app.talaria.run.Moment
import app.talaria.run.Moments
import app.talaria.run.StepStatus
import app.talaria.ui.common.Movement
import app.talaria.ui.common.PlaysOn
import app.talaria.ui.theme.T
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filter

/** The steps of the live task here that end well, as they do. Null: a chat's history, a sheet: there a tick is only there. */
internal val LocalStepsDone = staticCompositionLocalOf<Flow<Moment.StepDone>?> { null }

@Composable
internal fun rememberStepsDone(moments: Moments, task: String): Flow<Moment.StepDone> =
    remember(moments, task) { moments.now.filterIsInstance<Moment.StepDone>().filter { it.task == task } }

/** The one tick of an open log that is being drawn: another step's ends it. */
private class Drawing { val move = Movement("tick", 190); var step: String? = null }
private val LocalDrawing = compositionLocalOf<Drawing?> { null }

/** [log], open, of a task at work ([live]): the tick of a step that ends well meanwhile is drawn from left to right. */
@Composable
internal fun DrawsTicks(live: Boolean, log: @Composable () -> Unit) {
    val drawing = remember { Drawing() }
    val done = LocalStepsDone.current.takeIf { live && !LocalAway.current }
    PlaysOn(done) { drawing.step = it.step; drawing.move.play() }
    CompositionLocalProvider(LocalDrawing provides drawing.takeIf { done != null }, log)
}

/** For the tick of [step]: only where its row was there while it was at work. */
@Composable
internal fun drawnTick(step: LogItem.Tool): Modifier {
    val atWork = remember(step.id) { step.status == StepStatus.Running || step.status == StepStatus.Waiting }
    val drawing = LocalDrawing.current
    if (!atWork || drawing == null) return Modifier
    val teal = T.ok
    return remember(drawing, step.id, teal) { drawsTick(drawing, step.id, teal) }
}

private fun drawsTick(drawing: Drawing, step: String, teal: Color): Modifier =
    Modifier.drawWithCache {
        val tick = Tick(size.width, teal)
        onDrawWithContent {
            val at = drawing.move.at
            if (at < 1f && drawing.step == step) with(tick) { draw(EaseOut.transform(at)) } else drawContent()
        }
    }

/** `Ico.check`, as far as it is drawn. */
private class Tick(width: Float, private val color: Color) {
    private val k = width / 24f
    private val line = Stroke(2.6f * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
    private val whole = PathMeasure().apply {
        val path = Path().apply {
            moveTo(5 * k, 12.5f * k)
            lineTo(9.5f * k, 17 * k)
            lineTo(19 * k, 7.5f * k)
        }
        setPath(path, false)
    }
    private val part = Path()
    fun androidx.compose.ui.graphics.drawscope.DrawScope.draw(far: Float) {
        part.reset()
        if (whole.getSegment(0f, whole.length * far, part, true)) drawPath(part, color, style = line)
    }
}
