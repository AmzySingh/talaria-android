package app.talaria.ui.list

// #117: the New chat button. A tap is as it always was; press and slide up to choose the agent above the thumb.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.data.AgentConfig
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Signature
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * New chat. Pressed and slid upward (with more than one agent), the agents unfold above the thumb; each one passed over
 * gives a light tick (Compose's haptics: the phone's own setting decides, no permission). Letting go over an agent opens
 * its new chat; anywhere else, or back on the button, nothing happens. The tap stays the way in for everyone.
 */
@Composable
internal fun NewChatButton(agents: List<AgentConfig>, marks: Map<String, Mark>, onTap: () -> Unit, onPick: (String) -> Unit, modifier: Modifier = Modifier, label: String = "New chat") {
    var open by remember { mutableStateOf(false) }
    var over by remember { mutableStateOf<String?>(null) }
    val rows = remember { mutableStateMapOf<String, Rect>() } // each choice, in the window
    var button by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val haptics = LocalHapticFeedback.current
    val pick by rememberUpdatedState(onPick)
    val many = agents.size > 1
    /** The agent whose row is under this point of the button, if any. */
    fun at(p: androidx.compose.ui.geometry.Offset): String? {
        val w = button?.takeIf { it.isAttached }?.localToWindow(p) ?: return null
        return rows.entries.firstOrNull { it.value.contains(w) }?.key
    }
    Column {
        // weight: the button is measured first and keeps its height; the choices take what is left (landscape, many agents).
        if (open) Column(
            Modifier.weight(1f, fill = false).padding(bottom = 10.dp).fillMaxWidth().clip(T.card).background(T.raised).border(1.dp, T.line, T.card).padding(6.dp).testTag("pullChoices"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            agents.forEach { a ->
                val on = over == a.id
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(T.row).background(if (on) T.goldTint else Color.Transparent)
                        .onGloballyPositioned { rows[a.id] = it.boundsInWindow() }.padding(horizontal = 14.dp).testTag("pull-${a.id}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Signature(marks[a.id], T.agent(a.color), 14.dp)
                    Text(a.name, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
        GoldButton(label, onTap, modifier.onGloballyPositioned { button = it }.pointerInput(many) {
            if (!many) return@pointerInput // one agent: nothing to choose
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var choosing = false
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        // A real lift-off arrives unconsumed; the phone taking the touch away (a call, the screen off) arrives consumed: no pick.
                        // Where it lets go decides, looked up now: after one quick slide the rows were laid out only after the last move.
                        if (!c.pressed) { if (choosing && !c.isConsumed) at(c.position)?.let(pick); break }
                        if (!choosing && down.position.y - c.position.y > viewConfiguration.touchSlop) { choosing = true; open = true }
                        if (!choosing) continue
                        c.consume() // from here on it isn't a tap, wherever it lets go
                        val now = at(c.position)
                        if (now != over) { over = now; if (now != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
                    }
                } finally { if (choosing) { open = false; over = null; rows.clear() } }
            }
        }.testTag("newChat"), leading = { StrokeIcon(Ico.plus, T.onGold, 20.dp) })
    }
}
