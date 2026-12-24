package app.talaria.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * An approval or question that came while a sheet covers the chat: every [Sheet] over it says so at its top. A sheet is
 * never closed by itself: a tap on the line closes it. [sheets] counts those open, which say it instead of the chat.
 */
class Waiting {
    var line by mutableStateOf(false)
    var sheets by mutableIntStateOf(0)
    var onSee: () -> Unit = {}
}

/** Null outside a chat. */
val LocalWaiting = compositionLocalOf<Waiting?> { null }

@Composable
internal fun WaitingLine(w: Waiting, onDismiss: () -> Unit) {
    DisposableEffect(w) { w.sheets++; onDispose { w.sheets-- } }
    val words = "Waiting for you · tap to see"
    // One spot that is always there (never quite empty: a screen reader forgets what has no size) and gets its words when
    // something waits: a change in it is read out, as in the chat's Announcer. A line that only appears might not be.
    Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().heightIn(min = 1.dp).semantics { liveRegion = LiveRegionMode.Polite; if (w.line) contentDescription = words }
        .then(if (w.line) Modifier.testTag("sheetWaiting").heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { onDismiss(); w.onSee() } else Modifier), contentAlignment = Alignment.CenterStart) {
        if (w.line) Text(words, color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 8.dp).clearAndSetSemantics { })
    }
}
