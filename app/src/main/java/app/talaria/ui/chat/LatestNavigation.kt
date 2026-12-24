package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.run.Conn
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** The existing notices and Jump button share one priority rule (§7.21). No work is requested here. */
@Composable
internal fun BoxScope.LatestNavigation(
    away: Boolean, active: RunUi?, needsOwner: Boolean, findOpen: Boolean, conn: Conn,
    showingSaved: Boolean, refreshing: Boolean, onRefresh: () -> Unit, onJump: () -> Unit, agentName: String = "The agent",
    /** HAND-6: opens the outline, the other half of the button. Null: nothing to outline. */
    onOutline: (() -> Unit)? = null,
) {
    val jump = away && !needsOwner && !findOpen
    // Reconnecting has one home: inside Jump while it is visible, in the usual notice otherwise.
    if (conn != Conn.Live && !(jump && conn == Conn.Reconnecting)) ConnPill(conn, Modifier.align(Alignment.TopCenter).padding(top = 4.dp), waitsFor = agentName.takeIf { active != null && app.talaria.run.waitsForOwner(active) })
    if (showingSaved && conn == Conn.Live) SavedPill(refreshing, Modifier.align(Alignment.TopCenter).padding(top = 4.dp), onRefresh)
    if (!jump) return
    val status = when {
        conn == Conn.Reconnecting -> "Reconnecting…"
        conn != Conn.Live || showingSaved -> null // the existing notice gets the reader's attention
        active == null || active.outcome != null || active.sendFailed -> null
        active.error is RunError.Compressing -> "Shortening this chat…"
        active.stopping -> "Stopping…"
        active.phase == RunPhase.Sending -> "Sending…"
        active.phase == RunPhase.Running || active.phase == RunPhase.Finishing -> "Working…"
        else -> null
    }
    BoxWithConstraints(Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 10.dp).widthIn(max = 360.dp)) {
        // Beside each other while both halves' words fit on their lines ("Shortening this chat…" too); larger text puts one above the other.
        val stacked = onOutline != null && maxWidth < 104.dp + 182.dp * LocalDensity.current.fontScale
        val shape = if (stacked) T.bubbleShape else T.chip
        val jumpTo = @Composable { m: Modifier ->
            Row(
                m.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onJump).padding(horizontal = 14.dp, vertical = 8.dp).testTag("jumpLatest"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StrokeIcon(Ico.down, T.text, 15.dp)
                Column(Modifier.weight(1f, fill = false).width(IntrinsicSize.Max)) {
                    Text("Jump to latest", color = T.text, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                    if (status != null) Text(status, color = T.text, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        val outline = @Composable { m: Modifier ->
            Row(
                m.heightIn(min = 48.dp).clickable(role = Role.Button) { onOutline?.invoke() }.padding(horizontal = 14.dp, vertical = 8.dp).testTag("jumpOutline"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StrokeIcon(Ico.lines, T.text, 15.dp)
                Text("Outline", color = T.text, fontFamily = Inter, fontSize = 13.sp)
            }
        }
        val pill = Modifier.clip(shape).background(T.surface3).border(1.dp, T.lineStrong, shape)
        when {
            onOutline == null -> jumpTo(pill)
            stacked -> Column(pill.width(IntrinsicSize.Max)) {
                outline(Modifier.fillMaxWidth())
                Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineStrong))
                jumpTo(Modifier.fillMaxWidth())
            }
            else -> Row(pill.height(IntrinsicSize.Min)) {
                outline(Modifier.fillMaxHeight())
                Box(Modifier.width(1.dp).fillMaxHeight().background(T.lineStrong))
                jumpTo(Modifier.fillMaxHeight())
            }
        }
    }
}
