package app.talaria.ui.list

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatSource
import app.talaria.links.WebAddress
import app.talaria.ui.chat.ClockFace
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.SheetItem
import app.talaria.ui.common.Signature
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * A chat not started in Talaria, in the chat list: as the other rows are, with where it was started before its first words. It
 * can only be read: nothing to swipe, and nothing about it is unread.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OtherRowView(row: ChatRow, from: ChatSource, mark: Mark?, face: ClockFace, onClick: () -> Unit, onLongClick: () -> Unit) {
    // An untitled chat has its first words as its title: they aren't said twice.
    val words = if (row.session.title.isNullOrBlank()) "" else WebAddress.plain(row.session.preview.orEmpty())
    Row(
        // Swept to the side as the others can be, nothing happens: without this it would count as a tap.
        Modifier.fillMaxWidth().clip(T.row).draggable(rememberDraggableState {}, Orientation.Horizontal).combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Chat options")
            .padding(horizontal = 12.dp, vertical = 10.dp).testTag("row-${row.session.id}"),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Box(Modifier.semantics { contentDescription = row.agent.name }.height(with(LocalDensity.current) { 25.sp.toDp() }), contentAlignment = Alignment.Center) {
            Signature(mark, T.agent(row.agent.color), 10.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(row.title, color = T.text, fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(rememberTimeLabel(row.session.activityEpoch, face), color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, maxLines = 1)
            }
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = T.text2, fontWeight = FontWeight.Medium)) { append(from.name) }
                if (words.isNotEmpty()) append(" · $words")
            }, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** What holding it offers: only what its own screen does. */
@Composable
internal fun OtherSheet(row: ChatRow, from: ChatSource, onContinue: () -> Unit, onDismiss: () -> Unit) =
    Sheet(onDismiss = onDismiss, padding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 26.dp), scrolls = true) {
        Text(row.title, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        Text("This chat is ${from.from}. You can read it here. To write in it, continue in a copy.", color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 8.dp).testTag("otherSays"))
        SheetItem("Continue in Talaria", onClick = onContinue)
    }
