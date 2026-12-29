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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.talaria.ui.common.Spinner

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
        val pill = Modifier.clip(shape).background(T.surface3).border(1.dp, T.lineTap, shape)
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

/** [waitsFor]: the agent whose prompt is open: it waits, it isn't working. */
@Composable
private fun ConnPill(conn: Conn, modifier: Modifier, waitsFor: String?) {
    AnimatedVisibility(conn != Conn.Live, modifier, enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut()) {
        Row(
            Modifier.background(T.surface3, T.chip).border(1.dp, T.lineStrong, T.chip).padding(horizontal = 14.dp, vertical = 7.dp).testTag("connPill"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (conn) {
                is Conn.CaughtUp -> {
                    StrokeIcon(Ico.check, T.ok, 14.dp)
                    Text(if (conn.steps == 0) "Back online" else "Back online · caught up ${conn.steps} ${if (conn.steps == 1) "step" else "steps"}", color = T.text, fontFamily = Inter, fontSize = 13.sp)
                }
                else -> {
                    Spinner(T.text, 13.dp)
                    Text(if (waitsFor != null) "Reconnecting… $waitsFor was waiting for your answer" else "Reconnecting… the agent is still working", color = T.text, fontFamily = Inter, fontSize = 13.sp)
                }
            }
        }
    }
}

/** §7.3: the refresh failed and the messages shown came from the phone. */
@Composable
private fun SavedPill(retrying: Boolean, modifier: Modifier, onRetry: () -> Unit) {
    Row(
        modifier.padding(horizontal = 12.dp).background(T.surface3, T.pill).border(1.dp, T.lineStrong, T.pill).padding(start = 14.dp, end = 4.dp).testTag("savedPill"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Showing saved messages.", color = T.text, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (retrying) Box(Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) { Spinner(T.text, 13.dp) }
        else Text("Retry", color = T.gold, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(T.chip).clickable(role = Role.Button, onClick = onRetry).padding(horizontal = 10.dp, vertical = 13.dp).testTag("savedRetry"))
    }
}
