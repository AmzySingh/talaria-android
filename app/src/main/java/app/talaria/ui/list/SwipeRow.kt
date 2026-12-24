package app.talaria.ui.list

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Which chat's buttons are showing: at most one, held by chat key. */
class SwipeState {
    var openKey by mutableStateOf<String?>(null)
        private set
    /** Where the open row is on screen, so a touch anywhere else closes it. */
    var openBounds: Rect = Rect.Zero
    fun open(key: String) { openKey = key }
    fun close() { openKey = null }
}

fun Modifier.closeSwipeOnTouchOutside(state: SwipeState): Modifier = composed {
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    onGloballyPositioned { coords[0] = it }.pointerInput(state) {
        awaitEachGesture {
            // Only watching: the touch still scrolls, taps or pulls as usual.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val at = coords[0]?.takeIf { it.isAttached }?.localToRoot(down.position) ?: return@awaitEachGesture
            if (state.openKey != null && !state.openBounds.contains(at)) state.close()
        }
    }
}

/**
 * §5.2: swiping left slides the row aside and reveals Archive and Delete. However long or fast, a swipe only
 * reveals: the buttons act, and only while the row is fully open can they be tapped or found by a screen reader.
 */
@Composable
fun SwipeRow(key: String, state: SwipeState, onArchive: () -> Unit, onDelete: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val buttonWidth = 84.dp * density.fontScale.coerceIn(1f, 1.5f)
    val reach = with(density) { (buttonWidth * 2).toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val open = state.openKey == key
    val settledOpen by remember(key, reach) { derivedStateOf { state.openKey == key && offset.value <= -reach + 1f } }
    val showing by remember { derivedStateOf { offset.value < 0f } }
    LaunchedEffect(open, reach) { offset.animateTo(if (open) -reach else 0f) }
    val drag = rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceIn(-reach, 0f)) } }
    Box(
        Modifier.fillMaxWidth().then(if (open) Modifier.onGloballyPositioned { state.openBounds = it.boundsInRoot() } else Modifier),
    ) {
        if (showing) Row(
            Modifier.matchParentSize().then(if (settledOpen) Modifier else Modifier.clearAndSetSemantics { }),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Absolute.Right,
        ) {
            SwipeButton("Archive", T.text, T.surface2, buttonWidth, settledOpen, "swipeArchive") { state.close(); onArchive() }
            SwipeButton("Delete", T.fail, T.errorBg, buttonWidth, settledOpen, "swipeDelete") { state.close(); onDelete() }
        }
        Box(
            Modifier.fillMaxWidth().absoluteOffset { IntOffset(offset.value.roundToInt(), 0) }.background(T.bg)
                .draggable(
                    drag, Orientation.Horizontal,
                    onDragStarted = { if (state.openKey != null && state.openKey != key) state.close() },
                    onDragStopped = { velocity ->
                        val reveal = if (velocity < -FLING) true else if (velocity > FLING) false else offset.value < -reach / 2
                        if (reveal) state.open(key) else if (state.openKey == key) state.close()
                        // Same state as before the drag: nothing else will animate it back into place.
                        offset.animateTo(if (reveal) -reach else 0f)
                    },
                ),
        ) { content() }
    }
}

private const val FLING = 900f

@Composable
private fun SwipeButton(label: String, color: Color, bg: Color, width: androidx.compose.ui.unit.Dp, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.width(width).fillMaxHeight().background(bg).clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = color, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false) }
}
