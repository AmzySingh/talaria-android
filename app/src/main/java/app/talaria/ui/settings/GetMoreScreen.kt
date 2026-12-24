package app.talaria.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.talaria.home.AddToPhone
import app.talaria.home.AndroidAddToPhone
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** In App settings: the way to [GetMoreScreen]. */
@Composable
internal fun GetMoreRow(onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(T.row).background(T.surface).border(1.dp, T.lineSoft, T.row)
        .clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 14.dp, vertical = 10.dp).testTag("getMore"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Text("Get more from Talaria", color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
    StrokeIcon(Ico.chevronRight, T.text3, 18.dp)
}

/**
 * EYES-2: what isn't seen by looking at the app: the widget and the tiles, with Android's own way to add them, and what the
 * fingers can do. [pickAgent]: there is more than one agent to pick from.
 */
@Composable
fun GetMoreScreen(pickAgent: Boolean, onBack: () -> Unit, add: AddToPhone = LocalContext.current.let { c -> remember(c) { AndroidAddToPhone(c) } }) {
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text("Get more from Talaria", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).testTag("getMorePage")) {
            Group("On your phone")
            var widgets by remember { mutableIntStateOf(add.widgets()) }
            var asked by remember { mutableIntStateOf(0) }
            var refused by remember { mutableStateOf(false) }
            LifecycleResumeEffect(Unit) { widgets = add.widgets(); onPauseOrDispose { } }
            // The home screen says nothing when it's done or refused: only the widget itself, a moment after it was placed.
            LaunchedEffect(asked) { if (asked > 0) repeat(10) { kotlinx.coroutines.delay(500); widgets = add.widgets() } }
            ToAdd("Home-screen widget", "addWidget", when {
                widgets > 0 -> "It’s on your home screen."
                refused -> "Your home screen can’t be asked from here. $BY_HAND"
                asked > 0 -> "Your home screen asks first. If it doesn’t: ${BY_HAND.replaceFirstChar { it.lowercase() }}"
                else -> null
            }) { refused = !add.askWidget(); if (!refused) asked++ }
            Line()
            val said = remember { mutableStateMapOf<AddToPhone.Tile, AddToPhone.Answer>() }
            for ((i, t) in listOf(Triple("Tile: tasks that need you", AddToPhone.Tile.Tasks, "Talaria"), Triple("Tile: quick note", AddToPhone.Tile.Note, "Quick note")).withIndex()) {
                val (name, tile, called) = t
                val byHand = "Swipe down twice from the top of the screen, tap the pencil, and drag “$called” to the others."
                if (i > 0) Line()
                ToAdd(name, "addTile-${tile.name}", if (!add.asksTiles) byHand else when (said[tile]) {
                    AddToPhone.Answer.Added -> "Added to your quick settings."
                    AddToPhone.Answer.Already -> "It’s in your quick settings already."
                    AddToPhone.Answer.No -> "Not added. To do it yourself: ${byHand.replaceFirstChar { it.lowercase() }}"
                    AddToPhone.Answer.Failed -> "Your phone couldn’t be asked. $byHand"
                    null -> null
                }, onAdd = if (add.asksTiles) ({ add.askTile(tile) { said[tile] = it } }) else null)
            }
            Group("In a chat")
            Tip("Pinch the conversation to see its outline"); Line()
            Tip("Hold some words in a reply to ask about them, save them or see where they came from")
            Group("In the list")
            Tip("Swipe a chat left to archive or delete it"); Line()
            Tip("Hold a chat to rename, pin or mark it unread")
            if (pickAgent) { Line(); Tip("Slide up from New chat to pick the agent") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private const val BY_HAND = "Hold an empty spot on your home screen, then choose Widgets and Talaria."

@Composable
private fun Group(title: String) = SectionLabel(title, Modifier.padding(top = 18.dp, bottom = 4.dp))

@Composable
private fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))

@Composable
private fun Tip(words: String) = Box(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(vertical = 7.dp), contentAlignment = Alignment.CenterStart) {
    Text(words, color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 21.sp)
}

/** [said]: how it stands, or how to do it by hand. [onAdd] null: Android can't be asked. */
@Composable
private fun ToAdd(name: String, tag: String, said: String?, onAdd: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Column(Modifier.weight(1f)) {
        Text(name, color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 21.sp)
        if (said != null) Text(said, color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("$tag-said"))
    }
    if (onAdd != null) PillButton("Add", onAdd, height = 48.dp, color = T.gold, weight = FontWeight.SemiBold, modifier = Modifier.semantics { contentDescription = "Add $name" }.testTag(tag))
}
