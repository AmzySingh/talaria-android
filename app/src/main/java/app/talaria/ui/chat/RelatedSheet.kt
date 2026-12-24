package app.talaria.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.SessionDto
import app.talaria.chat.Related
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** #110: the chats this one was branched from or into. A tap opens one in this one's place. Titles are the agent's words: plain, one line. */
@Composable
fun RelatedSheet(links: List<Related.Link>, onOpen: (SessionDto) -> Unit, onDismiss: () -> Unit) {
    Sheet(onDismiss) {
        Text("Related chats", color = T.text, fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() })
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(Related.Kind.From to "Branched from", Related.Kind.Branch to "Branched from this chat", Related.Kind.Sibling to "Also branched from that chat").forEach { (kind, heading) ->
                val these = links.filter { it.kind == kind }
                if (these.isEmpty()) return@forEach
                Text(heading, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp).semantics { heading() })
                these.forEach { l ->
                    val title = app.talaria.links.WebAddress.plain(l.session.title.orEmpty().ifBlank { l.session.preview.orEmpty() }).ifBlank { "Untitled chat" }
                    Text(title, color = T.text, fontFamily = Inter, fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Open this chat") { onOpen(l.session) }
                            .wrapContentHeight().padding(horizontal = 14.dp).testTag("related-${l.session.id}"))
                }
            }
        }
    }
}
