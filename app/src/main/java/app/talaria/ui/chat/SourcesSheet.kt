package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.links.CitedReply
import app.talaria.links.Source
import app.talaria.links.WebAddress
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** A letter per site. Nothing is fetched: the app only ever calls the agents. */
@Composable
private fun Tile(site: String, size: Dp, font: Float, modifier: Modifier = Modifier) {
    Box(modifier.size(size).background(T.tiles[Math.floorMod(site.hashCode(), T.tiles.size)], RoundedCornerShape(size * 0.28f)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        // Fixed to the tile, not the text size: it's a picture, and the site's name is beside it.
        val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        Text(site.firstOrNull { it.isLetterOrDigit() || it == '[' }?.uppercase() ?: "?", color = T.bg, fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = (font / scale).sp, lineHeight = (font / scale).sp)
    }
}

@Composable
fun SourcesPill(sources: List<Source>, onClick: () -> Unit) {
    val words = if (sources.size == 1) "1 source" else "${sources.size} sources"
    Row(
        Modifier.heightIn(min = 48.dp).clip(T.chip).border(1.dp, T.lineStrong, T.chip).clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = words }.padding(start = 8.dp, end = 13.dp, top = 6.dp, bottom = 6.dp).testTag("sources"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-5).dp)) {
            sources.map { it.address.site }.distinct().take(3).forEach { Tile(it, 20.dp, 9.5f, Modifier.border(2.dp, T.bg, RoundedCornerShape(7.dp)).padding(2.dp)) }
        }
        Text(words, color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
    }
}

/** Cited pages only: the number the text points to it with, page title, the site it really opens, and the reply's own words for it. */
@Composable
fun SourcesSheet(cited: CitedReply, onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    val toaster = LocalToaster.current
    Sheet(onDismiss) {
        Text("Sources", color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp).semantics { heading() })
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).testTag("sourceList")) {
            cited.sources.forEachIndexed { i, s ->
                if (i > 0) Box(Modifier.fillMaxWidth().padding(start = 48.dp).heightIn(min = 1.dp).background(T.lineSoft))
                Row(
                    Modifier.fillMaxWidth().clip(T.small).clickable(role = Role.Button, onClickLabel = "Open ${s.address.site}") {
                        runCatching { uri.openUri(s.address.url) }.onFailure { toaster.show("This phone has no app to open links.") }
                    }.padding(horizontal = 4.dp, vertical = 12.dp).testTag("source-$i"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Tile(s.address.site, 32.dp, 15f)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.numbers.joinToString("") { "[$it]" }.let { if (it.isEmpty()) s.title else "$it ${s.title}" }, color = T.text, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(WebAddress.shortSite(s.address.site, 48), color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                        s.note?.let { Text(it, color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp) }
                    }
                }
            }
            if (cited.unlinked.isNotEmpty()) Text("Also mentioned without a link: ${cited.unlinked.joinToString(", ")}", color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 12.dp).testTag("unlinked"))
        }
    }
}
