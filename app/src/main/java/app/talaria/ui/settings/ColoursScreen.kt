package app.talaria.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.ui.common.Dot
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palette
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** Settings → Colours (§5.1b). What is tapped applies at once. */
@Composable
fun ColoursScreen(graph: AppGraph, onBack: () -> Unit) {
    val toaster = LocalToaster.current
    val look by graph.look.collectAsState()
    // The app's scope: leaving the screen at once must not lose the choice.
    fun choose(change: (Look) -> Look) {
        graph.scope.launch {
            try { graph.store.updateSettings { it.copy(look = change(it.look)) } } catch (_: java.io.IOException) { toaster.show("Couldn't save that. Your phone may be full.") }
        }
    }
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text("Colours", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Group("Mode") {
                Look.Mode.entries.forEach { m ->
                    Choice(m.name, if (m == Look.Mode.System) "As your phone" else null, look.mode == m, "mode-${m.name}", null) { choose { it.copy(mode = m) } }
                }
            }
            Group("When it's dark") { Palettes.dark.forEach { p -> Choice(p.name, p.about, look.dark == p, "look-${p.name}", p) { choose { it.copy(dark = p) } } } }
            Group("When it's light") { Palettes.light.forEach { p -> Choice(p.name, p.about, look.light == p, "look-${p.name}", p) { choose { it.copy(light = p) } } } }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    SectionLabel(title, Modifier.padding(horizontal = 4.dp).semantics { heading() })
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Choice(name: String, about: String?, on: Boolean, tag: String, preview: Palette?, onChoose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(T.row).background(if (on) T.goldTint else T.surface).border(1.dp, if (on) T.gold else T.lineSoft, T.row)
            .selectable(selected = on, role = Role.RadioButton, onClick = onChoose).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (preview != null) Preview(preview)
        Column(Modifier.weight(1f)) {
            Text(name, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (about != null) Text(about, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        }
        if (on) StrokeIcon(Ico.check, T.gold, 18.dp)
    }
}

/** The look's own background, bubble, words and main button. */
@Composable
private fun Preview(p: Palette) {
    Row(
        Modifier.size(84.dp, 40.dp).background(p.bg, T.code).border(1.dp, p.lineStrong, T.code).padding(horizontal = 8.dp).clearAndSetSemantics { },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) { listOf(p.bubble, p.text, p.gold).forEach { Dot(it, 16.dp) } }
}

/** In App settings: what is chosen, and the way to change it. */
@Composable
internal fun ColoursRow(look: Look, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(T.row).background(T.surface).border(1.dp, T.lineSoft, T.row)
            .clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 14.dp, vertical = 10.dp).testTag("colours"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (look.mode == Look.Mode.System) Text("Follows your phone: ${look.dark.name} when dark, ${look.light.name} when light", color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 21.sp)
            else {
                Text(look.mode.name, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(if (look.mode == Look.Mode.Dark) look.dark.name else look.light.name, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            }
        }
        Text("Change", color = T.text2, fontFamily = Inter, fontSize = 14.sp)
    }
}
