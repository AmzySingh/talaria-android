package app.talaria.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * A small movement that something real starts: once, for [ms], and then nothing runs. [at] goes from 0 to 1 and is 1 at rest, which is how the
 * screen looks without it. Read [at] while drawing only: then no frame of it composes or lays out anything.
 */
@Stable
internal class Movement(val name: String, private val ms: Int) {
    private val far = mutableFloatStateOf(1f)
    val at: Float get() = far.floatValue

    /** At its beginning, before the first frame of it is drawn. */
    fun begin() = move(0f)
    fun end() = move(1f)

    /** From its beginning to its end; at the end at once when it is given up. */
    suspend fun play() {
        begin()
        try { animate(0f, 1f, animationSpec = tween(ms, easing = LinearEasing)) { v, _ -> move(v) } } finally { end() }
    }

    private fun move(to: Float) {
        if (far.floatValue == to) return
        far.floatValue = to
        seen?.invoke(name, to)
    }

    internal companion object {
        /** Tests look here. */
        @Volatile var seen: ((name: String, at: Float) -> Unit)? = null
    }
}

/** Runs [block] while the app is in front, and stops it as soon as it isn't. */
private suspend fun Lifecycle.whileInFront(otherwise: () -> Unit = {}, block: suspend () -> Unit) =
    currentStateFlow.map { it == Lifecycle.State.RESUMED }.distinctUntilChanged().collectLatest { if (it) block() else otherwise() }

/**
 * [play] for each of the [events] that happens while this is on the screen, with nothing over it; a newer one ends the last. Not at all with
 * "Remove animations". Locked or left, what plays ends; [end]: also what was only begun.
 */
@Composable
internal fun <E> PlaysOn(events: Flow<E>?, end: () -> Unit = {}, play: suspend (E) -> Unit) {
    val covered = LocalCovered.current
    val ctx = LocalContext.current
    val life = LocalLifecycleOwner.current.lifecycle
    val now by rememberUpdatedState(play)
    LaunchedEffect(events, covered, life) {
        if (events == null || covered) return@LaunchedEffect
        try { life.whileInFront(otherwise = end) { events.collectLatest { if (animationsOff(ctx)) end() else now(it) } } } finally { end() }
    }
}

/** Belongs to one thing that has just happened: the first who shows it at once may [take] it, nobody after that. */
class JustNow {
    private val since = now()
    private val taken = AtomicBoolean()
    fun take(): Boolean = taken.compareAndSet(false, true) && now() - since < SHOWN_MS

    companion object {
        /** Tests set the time. */
        @Volatile internal var now: () -> Long = android.os.SystemClock::uptimeMillis
        private const val SHOWN_MS = 1_000L
    }
}

/** The movement of something that comes on the screen because of [news]: it is at its beginning in the first frame already. */
@Composable
internal fun rememberMovement(name: String, ms: Int, news: JustNow?): Movement {
    val ctx = LocalContext.current
    val life = LocalLifecycleOwner.current.lifecycle
    val move = remember(news) { Movement(name, ms).also { if (news?.take() == true && !animationsOff(ctx)) it.begin() } }
    LaunchedEffect(move, life) { if (move.at < 1f) life.whileInFront(otherwise = move::end) { if (move.at < 1f) move.play() } }
    return move
}
