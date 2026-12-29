package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.ModelOptions
import app.talaria.chat.ModelCatalog
import app.talaria.run.ModelChoice
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** What the agent lists, and which of it the chat's next message goes with. */
internal class ListedModels(/** Null: not loaded (yet). */ val options: ModelOptions?, choice: ModelChoice) {
    val entries = ModelCatalog.entries(options)
    /** Always there and in full, even while loading, after a failure, or when the agent didn't list it. */
    val selected = ModelCatalog.selected(options, choice.model, choice.provider)
    val activeProvider = ModelCatalog.activeProvider(options, choice.model, choice.provider)
    /** The chat's model can think. */
    val reasoning = entries.firstOrNull { it.model == selected.model && (activeProvider == null || it.provider == activeProvider) }?.reasoning ?: true
    fun isSelected(e: ModelCatalog.Entry) = selected.model != null && activeProvider == e.provider && e.model == selected.model
}

/**
 * The picker's "All models": the agent's whole list, by provider, with a search box when it is long. [failed]: it couldn't be read;
 * [notRefreshed]: nor on a tap on Refresh, so the old one still shows.
 */
@Composable
internal fun AllModels(
    listed: ListedModels, agentName: String?, failed: Boolean, notRefreshed: Boolean, refreshing: Boolean,
    /** The providers opened, by slug. */
    expanded: MutableMap<String, Boolean>, query: MutableState<String>,
    onRefresh: () -> Unit, onPick: (ModelCatalog.Entry) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("All models", Modifier.padding(horizontal = 4.dp).weight(1f))
            Text(
                if (refreshing) "Refreshing…" else "Refresh", color = T.text3, fontFamily = Inter, fontSize = 12.5.sp,
                modifier = Modifier.clip(T.chip).clickable(enabled = !refreshing, role = Role.Button, onClickLabel = "Read the list of models again", onClick = onRefresh)
                    .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 8.dp),
            )
        }
        if (listed.options != null && notRefreshed && failed) Text("Couldn't refresh. This is the last list.", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp,
            modifier = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
        // Its row in the list says it, if it has one there; else, also while loading or after a failure, it is said here.
        if (listed.entries.none(listed::isSelected)) CurrentModel(listed.selected)
        if (listed.options == null && failed) {
            Text("Couldn't load the models from ${agentName ?: "this agent"}. Tap Refresh to try again. Sending still uses the chat's model.",
                color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
        } else if (listed.options == null) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { Spinner(T.text3, 16.dp) }
        } else if (listed.entries.isEmpty()) {
            Text("This agent didn't list any models." + if (listed.selected.isDefault) " It will use its default." else "", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
        } else {
            // Agents with many providers list dozens of models: a search box finds one fast.
            val searchable = listed.entries.size > SEARCH_FROM
            if (searchable) ModelSearch(query)
            val q = if (searchable) query.value.trim() else "" // never by words that can't be seen or cleared
            val shown = if (q.isEmpty()) listed.entries else listed.entries.filter { it.model.contains(q, true) || it.providerName.contains(q, true) }
            if (shown.isEmpty()) Text("No model matches “$q”.", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(4.dp))
            val byProvider = shown.groupBy { it.provider }
            val single = byProvider.size == 1 || q.isNotEmpty()
            byProvider.entries.forEachIndexed { idx, (prov, list) ->
                val stays = idx == 0 || list.any(listed::isSelected) // always open: its heading isn't a button
                val open = single || stays || expanded[prov] == true
                if (!single) {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small)
                            .then(if (stays) Modifier.semantics { heading() } else Modifier.clickable(role = Role.Button) { expanded[prov] = !open }.semantics { stateDescription = if (open) "Expanded" else "Collapsed" })
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(list.first().providerName + if (!open) " · ${list.size}" else "", color = T.text3, fontFamily = Inter, fontSize = 12.5.sp)
                    }
                }
                ModelCatalog.statusLine(listed.options, prov)?.let { line ->
                    Text(if (single && (byProvider.size > 1 || q.isNotEmpty())) "${list.first().providerName}: $line" else line, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 12.dp).testTag("limit-$prov"))
                }
                if (open) Column(Modifier.selectableGroup().testTag("provider-$prov")) {
                    list.forEachIndexed { i, e ->
                        val sel = listed.isSelected(e)
                        if (i > 0) ModelDivider()
                        ModelRow(ModelCatalog.shortName(e.model), if (sel && listed.selected.isDefault) " · Default" else "", sel, Modifier.testTag("model-${e.model}"), checkTag = "modelCheck-${e.model}") { onPick(e) }
                    }
                }
            }
        }
    }
}

/** The chat's model, when it has no row in the list. */
@Composable
private fun CurrentModel(selected: ModelCatalog.Selected) = Column(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(T.row).background(T.chosen).border(1.dp, T.goldBorder, T.row)
        .semantics(mergeDescendants = true) {}
        .padding(horizontal = 12.dp, vertical = 10.dp).testTag("currentModel"),
    verticalArrangement = Arrangement.Center,
) {
    Text(selected.model ?: "Agent’s default model", color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    val note = listOfNotNull("Default".takeIf { selected.isDefault && selected.model != null }, selected.providerName).joinToString(" · ")
    if (note.isNotEmpty()) Text(note, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
}

@Composable
private fun ModelSearch(query: MutableState<String>) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.surface2, T.small).border(1.dp, T.lineSoft, T.small)
        .padding(start = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    var words by query
    StrokeIcon(Ico.search, T.text3, 16.dp)
    Box(Modifier.weight(1f).padding(start = 8.dp, end = if (words.isEmpty()) 12.dp else 0.dp), contentAlignment = Alignment.CenterStart) {
        if (words.isEmpty()) Text("Search models", color = T.placeholder, fontFamily = Inter, fontSize = 14.5.sp, modifier = Modifier.clearAndSetSemantics { })
        BasicTextField(
            words, { words = it }, singleLine = true,
            textStyle = TextStyle(fontFamily = Inter, fontSize = 14.5.sp, color = T.text),
            cursorBrush = SolidColor(T.gold),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search models" }.testTag("modelSearch"),
        )
    }
    if (words.isNotEmpty()) IconTap(onClick = { words = "" }, label = "Clear search", modifier = Modifier.testTag("clearModelSearch")) {
        StrokeIcon(Ico.cross, T.text3, 14.dp)
    }
}

@Composable
internal fun ModelDivider() = Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))

/** A model to pick; [after]: what is said of it, quieter. */
@Composable
internal fun ModelRow(name: String, after: String, on: Boolean, modifier: Modifier, checkTag: String? = null, onPick: () -> Unit) = Row(
    modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).background(if (on) T.chosenRow else Color.Transparent)
        .selectable(selected = on, role = Role.RadioButton, onClick = onPick).padding(horizontal = 12.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(buildAnnotatedString {
        append(name)
        if (after.isNotEmpty()) { pushStyle(SpanStyle(color = T.text3)); append(after); pop() }
    }, color = T.text, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (on) StrokeIcon(Ico.check, T.gold, 18.dp, if (checkTag != null) Modifier.testTag(checkTag) else Modifier)
}

private const val SEARCH_FROM = 12
