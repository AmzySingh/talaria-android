package app.talaria.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay

/** Stroke icons traced from the mock-up's SVGs (24×24 viewBox). */
object Ico {
    /** How thick most lines are, of 24. */
    private const val THIN = 1.75f

    private fun stroke(name: String, width: Float, vararg paths: String, filled: Boolean = false) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach { d ->
                addPath(
                    pathData = addPathNodes(d),
                    fill = if (filled) SolidColor(Color.White) else null,
                    stroke = if (filled) null else SolidColor(Color.White),
                    strokeLineWidth = width,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r},$cy a$r,$r 0 1,0 ${2 * r},0 a$r,$r 0 1,0 ${-2 * r},0"

    val search = stroke("search", THIN, circle(11f, 11f, 7f), "m20 20-3.5-3.5")
    val spinner = stroke("spinner", 3f, "M21 12a9 9 0 1 1-9-9")
    val plus = stroke("plus", 2.4f, "M12 5v14M5 12h14")
    val back = stroke("back", THIN, "M15 6l-6 6 6 6")
    val chevronUp = stroke("chevronUp", THIN, "m6 15 6-6 6 6")
    val chevronDown = stroke("chevronDown", THIN, "m6 9 6 6 6-6")
    val chevronRight = stroke("chevronRight", THIN, "m9 6 6 6-6 6")
    val dots = stroke("dots", 1f, circle(12f, 5f, 1.8f), circle(12f, 12f, 1.8f), circle(12f, 19f, 1.8f), filled = true)
    val check = stroke("check", 2.6f, "M5 12.5l4.5 4.5L19 7.5")
    /** #110: the list beside a chat, on a tablet. */
    val panel = stroke("panel", THIN, "M5,4 h14 a2,2 0 0 1 2,2 v12 a2,2 0 0 1 -2,2 h-14 a2,2 0 0 1 -2,-2 v-12 a2,2 0 0 1 2,-2 z", "M9 4v16")
    val expand = stroke("expand", THIN, "M14 5h5v5", "M19 5l-6 6", "M10 19H5v-5", "M5 19l6-6")
    val shrink = stroke("shrink", THIN, "M19 10h-5V5", "M14 10l6-6", "M5 14h5v5", "M10 14l-6 6")
    val cross = stroke("cross", 2.6f, "M6 6l12 12M18 6L6 18")
    val copy = stroke("copy", THIN, "M11,9 h7 a2,2 0 0 1 2,2 v7 a2,2 0 0 1 -2,2 h-7 a2,2 0 0 1 -2,-2 v-7 a2,2 0 0 1 2,-2 z", "M5 15V5a2 2 0 0 1 2-2h8")
    val share = stroke("share", THIN, circle(18f, 5f, 2.6f), circle(6f, 12f, 2.6f), circle(18f, 19f, 2.6f), "M8.4 10.7l7.2-4.3M8.4 13.3l7.2 4.3")
    val lines = stroke("lines", THIN, "M4 6h16M4 12h16M4 18h10")
    val down = stroke("down", THIN, "M12 5v14M6 13l6 6 6-6")
    /** #118: a bookmark, kept to use again (saved answers and questions). */
    val playbook = stroke("playbook", THIN, "M7 3h10a1 1 0 0 1 1 1v17l-6-4-6 4V4a1 1 0 0 1 1-1z")
    /** 1.12.1 (#195): the lines of the "+" sheet. */
    val image = stroke("image", THIN, "M5,5 h14 a2,2 0 0 1 2,2 v10 a2,2 0 0 1 -2,2 h-14 a2,2 0 0 1 -2,-2 v-10 a2,2 0 0 1 2,-2 z", "m4 17 5-5 4 4 3-3 4 4")
    val camera = stroke("camera", THIN, "M4 8h3l2-3h6l2 3h3v11H4z", circle(12f, 13f, 3.4f))
    val file = stroke("file", THIN, "M7 3h7l4 4v14H7z", "M14 3v4h4")
    val edit = stroke("edit", THIN, "M4 20l1-4.5L16.5 4l3.5 3.5L8.5 19z", "M14 6.5l3.5 3.5")
    val retry = stroke("retry", THIN, "M20 11a8 8 0 1 0-2.3 5.7", "M20 5v6h-6")
    val alert = stroke("alert", THIN, circle(12f, 12f, 9f), "M12 7.5v5.5M12 16.5h.01")
    /** #109: two speech bubbles, a second voice. */
    val opinion = stroke("opinion", THIN, "M3 4h12v8H8l-5 4z", "M18 8h3v9l-3-2.5h-7V13")
    val info = stroke("info", THIN, circle(12f, 12f, 9f), "M12 11v5.5M12 7.5h.01")
    val clock = stroke("clock", THIN, circle(12f, 12f, 9f), "M12 7v5l3 2")
    val mic = stroke("mic", THIN, "M12,3 a3,3 0 0 1 3,3 v5 a3,3 0 0 1 -6,0 v-5 a3,3 0 0 1 3,-3 z", "M5 11a7 7 0 0 0 14 0M12 18v3")
    /** 1.11.1 (#118): Saved: a tray. */
    val tray = stroke("tray", THIN, "M3 13h5l1.5 3h5l1.5-3h5", "M5.5 5h13l2.5 8v5a1 1 0 0 1-1 1h-16a1 1 0 0 1-1-1v-5z")
    /** 1.11.4 (#184): Projects, two linked workspaces side by side. */
    val projects = stroke(
        "projects",
        THIN,
        "M4.5,5 h3.5 a1.5,1.5 0 0 1 1.5,1.5 v11 a1.5,1.5 0 0 1 -1.5,1.5 h-3.5 a1.5,1.5 0 0 1 -1.5,-1.5 v-11 a1.5,1.5 0 0 1 1.5,-1.5 z",
        "M16,5 h3.5 a1.5,1.5 0 0 1 1.5,1.5 v11 a1.5,1.5 0 0 1 -1.5,1.5 h-3.5 a1.5,1.5 0 0 1 -1.5,-1.5 v-11 a1.5,1.5 0 0 1 1.5,-1.5 z",
        "M9.5 12h5",
    )
    /** #193: Agents in the list's menu. */
    val person = stroke("person", THIN, circle(12f, 8f, 4f), "M4.5 20.5a7.5 7.5 0 0 1 15 0")
    /** #193: a task that was stopped. */
    val stop = stroke("stop", 2.4f, "M7 7h10v10H7z")
    val send = stroke("send", 2.6f, "M12 19V5M6 11l6-6 6 6")
    val gear = stroke("gear", THIN, circle(12f, 12f, 3f),
        "M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06A1.65 1.65 0 0 0 4.68 15a1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06A1.65 1.65 0 0 0 9 4.68a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06A1.65 1.65 0 0 0 19.4 9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z")
}

@Composable
fun StrokeIcon(v: ImageVector, tint: Color = T.text, size: Dp = 20.dp, modifier: Modifier = Modifier) =
    Icon(v, contentDescription = null, tint = tint, modifier = modifier.size(size))

@Composable
fun CopyIcon(size: Dp = 17.dp) = StrokeIcon(Ico.copy, T.text3, size)

/** Both Find views use the same chevrons; direction follows the match's place on screen. */
@Composable
fun MatchChevron(up: Boolean, enabled: Boolean) {
    val icon = if (up) Ico.chevronUp else Ico.chevronDown
    StrokeIcon(icon, if (enabled) T.text else T.text3, 18.dp, Modifier.testTag(icon.name))
}

/**
 * Round, borderless icon button with a 48dp target and a spoken label. Held, it shows that label (EYES-10), and letting go then doesn't
 * press it. [saysName] off: a slow press presses it, as for Send and Stop, where it has to.
 */
@Composable
fun IconTap(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp, // Android's touch target
    background: Color = Color.Transparent,
    enabled: Boolean = true,
    saysName: Boolean = true,
    content: @Composable () -> Unit,
) {
    var held by remember { mutableStateOf(false) }
    var named by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    if (named && !held) LaunchedEffect(Unit) { delay(NAME_MS); named = false }
    Box(
        modifier
            .size(size)
            .then(if (saysName) Modifier.whenHeld { held = it; if (it) { named = true; haptic.performHapticFeedback(HapticFeedbackType.LongPress) } } else Modifier)
            .clip(CircleShape)
            .background(background)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .semantics { contentDescription = label; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        content()
        if (named && !LocalLocked.current) NameLabel(label)
    }
}

/** How long the name stays after the finger has gone. */
private const val NAME_MS = 1_500L

/** [on] with true once a finger has rested here, false when it goes. What was held is no tap: the button inside gets none of it any more. Screen readers are told of nothing new. */
private fun Modifier.whenHeld(on: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // Let go, moved away or taken by a list that scrolls: not held.
        if (withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation(PointerEventPass.Initial); true } != null) return@awaitEachGesture
        try {
            on(true)
            do { val e = awaitPointerEvent(PointerEventPass.Initial); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
        } finally { on(false) }
    }
}

/** Taps go through it to what lies under it. */
private val UNTOUCHED = PopupProperties(flags = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

/** An icon's name, above it (the finger lies on it), or below at the top of the screen. It takes no taps and no focus, so a keyboard stays. */
@Composable
private fun NameLabel(name: String) {
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    val place = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val above = anchorBounds.top - gap - popupContentSize.height
                return IntOffset(
                    (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(gap, maxOf(gap, windowSize.width - gap - popupContentSize.width)),
                    if (above >= 8 * gap) above else anchorBounds.bottom + gap, // 48 dp: clear of the phone's own bar
                )
            }
        }
    }
    Popup(popupPositionProvider = place, properties = UNTOUCHED) {
        Text(name, color = T.bg, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 260.dp).background(T.text, T.small).padding(horizontal = 10.dp, vertical = 6.dp).testTag("iconName"))
    }
}

/** True when the user turned on "Remove animations" (§5.1 motion). */
@Composable
fun reduceMotion(): Boolean {
    val ctx = LocalContext.current
    return remember { animationsOff(ctx) }
}

/** As the phone has it this moment. */
internal fun animationsOff(ctx: android.content.Context) = android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

@Composable
fun Spinner(color: Color = T.gold, size: Dp = 14.dp) {
    val still = reduceMotion()
    val angle = if (still) 0f else {
        val tr = rememberInfiniteTransition(label = "spin")
        val a by tr.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "a")
        a
    }
    StrokeIcon(Ico.spinner, color, size, Modifier.rotate(angle))
}

@Composable
fun Dot(color: Color, size: Dp = 8.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).background(color, CircleShape))
