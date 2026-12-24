package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.data.Drafts
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.Dot
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/**
 * Where shared text goes: a new chat with an agent, or one of the [recent] chats (#55; from what the list holds, nothing asked).
 * #110: or any of the [loaded] chats, chosen from a list with a search. It lands in that box; the owner sends it. Nothing shows while locked.
 */
@Composable
fun ShareSheet(graph: AppGraph, recent: List<app.talaria.ui.list.ChatRow>, onOpen: (agentId: String) -> Unit, onOpenChat: (app.talaria.ui.list.ChatRow) -> Unit, loaded: List<app.talaria.ui.list.ChatRow> = emptyList()) {
    val shared = graph.shared.collectAsState().value
    // Before the lock's return: what was being chosen is still there after it, and after the question about a draft.
    var choosing by rememberSaveable(shared) { mutableStateOf(false) }
    val words = rememberSaveable(shared) { mutableStateOf("") }
    val only = rememberSaveable(shared) { mutableStateOf<String?>(null) }
    if (LocalLocked.current || shared == null) return
    val agents by graph.agents.collectAsState()
    val toaster = LocalToaster.current
    var addTo by remember(shared) { mutableStateOf<String?>(null) }
    // The chats offered stay as they were when this share arrived: a list refreshing meanwhile doesn't move them under a tap.
    // Shared as the app starts, the lists aren't there yet: each agent's are taken when its list first has some.
    val offered = remember(shared) { FirstOfEach(RECENT_SHARE) }.take(recent)
    val every = remember(shared) { FirstOfEach(Int.MAX_VALUE) }.take(loaded)
    fun done() { graph.shared.compareAndSet(shared, null) } // never a newer one
    // 1.11.1 (#118): shared text (a link) can be saved for later instead: that needs no agent (review r1).
    val keepable = shared.collected == null && shared.files.isEmpty() && shared.text.isNotEmpty()
    var keeping by remember(shared) { mutableStateOf(false) }
    if (shared.isEmpty || (agents.isEmpty() && !keepable)) {
        LaunchedEffect(shared) { done(); toaster.show(if (agents.isEmpty()) "Add an agent first, then share again." else "Only text, pictures and documents can be shared.") }
        return
    }
    /** Into the box at [key], then [open] it. */
    fun put(key: String, open: () -> Unit) {
        graph.drafts.update(key) { it.copy(text = Drafts.joined(it.text, shared.text)) }
        done()
        if (shared.files.isNotEmpty()) graph.importer.add(key, shared.files.map { android.net.Uri.parse(it) })
        shared.collected?.forEach { id -> graph.importer.addKept(key) { graph.collected.photoBytes(id) } } // 1.11.1 (#118): photos from Collected
        graph.scope.launch { runCatching { graph.drafts.flush() } }
        open()
    }
    // Where it goes: a new chat with an agent, or a chat already there. A box with something unsent in it is asked about first.
    class Target(val key: String, val name: String, val open: () -> Unit)
    val chats = (offered + every).filter { r -> agents.any { it.id == r.agent.id } }.distinctBy { it.key }
    val targets = agents.map { a -> Target(Drafts.newChat(a.id), "Your new chat with ${a.name}") { onOpen(a.id) } } +
        chats.map { r -> Target(r.key, "“${title(r)}”") { onOpenChat(r) } }
    fun choose(t: Target) { if (!graph.drafts[t.key].unsent) put(t.key, t.open) else addTo = t.key }
    val add = addTo?.let { k -> targets.firstOrNull { it.key == k } }
    if (addTo != null && add == null) LaunchedEffect(addTo) { addTo = null } // its agent was removed meanwhile
    if (add != null) {
        ConfirmDialog("Add it to your draft?", "${add.name} already has something that isn't sent. What you share goes below it. Nothing is sent.", "Add it",
            onConfirm = { put(add.key, add.open) }, onDismiss = { addTo = null })
        return
    }
    Sheet(onDismiss = { done() }) {
        if (choosing) {
            androidx.activity.compose.BackHandler { choosing = false } // back to the share, not away with it
            ChatChooser(chats, agents, words, only, onBack = { choosing = false }) { r -> choose(targets.first { it.key == r.key }) }
            return@Sheet
        }
        androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState()).testTag("shareSheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (shared.collected != null) "Use in" else "Share with", color = T.text, fontFamily = Inter, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 4.dp))
            shared.collected?.size?.takeIf { it > 0 }?.let { n -> Text(if (n == 1) "1 photo" else "$n photos", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
            if (shared.files.isNotEmpty()) Text(if (shared.files.size == 1) "1 file" else "${shared.files.size} files", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp))
            if (shared.text.isNotEmpty()) Text(shared.text, color = T.text2, fontFamily = Inter, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
            if (shared.cut) Text("It was too long: only the first 20,000 characters are kept.", color = T.gold, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
            if (shared.defused) Text("It had commands for the agent in it, like @file:. They are switched off.", color = T.gold, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
            if (agents.isEmpty()) Text("Add an agent to send it to a chat. You can keep it for later now.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
            if (offered.isNotEmpty()) Text("New chat", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp))
            agents.forEach { a ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(T.small).clickable(role = Role.Button) { choose(targets.first { it.key == Drafts.newChat(a.id) }) }
                        .padding(horizontal = 14.dp, vertical = 8.dp).testTag("share-${a.id}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Dot(T.agent(a.color), 9.dp)
                    Text(a.name, color = T.text, fontFamily = Inter, fontSize = 15.5.sp)
                }
            }
            if (offered.any { r -> agents.any { it.id == r.agent.id } }) {
                Text("Or a chat you're having", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp))
                offered.filter { r -> agents.any { it.id == r.agent.id } }.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(T.small).clickable(role = Role.Button) { choose(targets.first { it.key == r.key }) }
                            .padding(horizontal = 14.dp, vertical = 8.dp).testTag("share-chat-${r.agent.id}-${r.session.id}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Dot(T.agent(r.agent.color), 9.dp)
                        Text(title(r), color = T.text, fontFamily = Inter, fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (agents.size > 1) Text(r.agent.name, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 110.dp))
                    }
                }
            }
            if (chats.isNotEmpty()) Text("Choose another chat…", color = T.gold, fontFamily = Inter, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { choosing = true }
                    .wrapContentHeight().padding(horizontal = 14.dp).testTag("shareMore"))
            // 1.11.1 (#118): or not now: shared text (a link) is saved for later, with no chat chosen. The share
            // stays until it is kept (review r1): refused (no room for notes) or not saved, the owner can still pick a chat or try again.
            if (keepable) Text("Save for later", color = T.gold, fontFamily = Inter, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, enabled = !keeping) {
                    keeping = true
                    graph.scope.launch {
                        try { graph.collected.addLink(shared.text); done(); toaster.show("Saved for 7 days.") }
                        catch (e: IllegalArgumentException) { toaster.show(e.message ?: "That couldn't be kept.") } catch (e: java.io.IOException) { toaster.show(e.message ?: "That couldn't be kept.") }
                        finally { keeping = false }
                    }
                }.wrapContentHeight().padding(horizontal = 14.dp).testTag("shareKeep"))
            if (agents.isNotEmpty()) Text("It goes in that chat's box. You send it.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

/**
 * #110: any chat the list holds (nothing more is fetched for it): pinned first, then the last touched; narrowed to one agent
 * and by words in the title. Titles are the agents' words: plain text, one line.
 */
@Composable
private fun ChatChooser(
    chats: List<app.talaria.ui.list.ChatRow>, agents: List<app.talaria.data.AgentConfig>, search: androidx.compose.runtime.MutableState<String>,
    narrowed: androidx.compose.runtime.MutableState<String?>, onBack: () -> Unit, onPick: (app.talaria.ui.list.ChatRow) -> Unit,
) {
    var words by search
    // An agent removed meanwhile narrows nothing: its choice is gone, so nothing could undo it.
    val only = narrowed.value?.takeIf { id -> agents.any { it.id == id } }
    val q = app.talaria.ui.list.ChatSearch(words)
    val shown = chats.filter { (only == null || it.agent.id == only) && q.finds(title(it)) }
        .sortedWith(compareBy({ !it.session.pinned }, { -it.session.activityEpoch }))
    androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            app.talaria.ui.common.IconTap(onClick = onBack, label = "Back") { app.talaria.ui.common.StrokeIcon(app.talaria.ui.common.Ico.back, T.text, 20.dp) }
            Text("Choose a chat", color = T.text, fontFamily = Inter, fontSize = 18.sp, modifier = Modifier.semantics { heading() })
        }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.surface, T.pill).border(1.dp, T.lineSoft, T.pill).padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (words.isEmpty()) Text("Search chat titles", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, modifier = Modifier.clearAndSetSemantics { }) // the box says it
            androidx.compose.foundation.text.BasicTextField(words, { words = it }, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = androidx.compose.ui.graphics.SolidColor(T.gold),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search chat titles" }.testTag("shareSearch"))
        }
        if (agents.size > 1) app.talaria.ui.common.ButtonRow(Modifier.selectableGroup(), 8.dp) {
            app.talaria.ui.common.SelectChip("All", only == null, { narrowed.value = null }, height = 48.dp, modifier = Modifier.testTag("shareFilter-all"))
            agents.forEach { a -> app.talaria.ui.common.SelectChip(a.name, only == a.id, { narrowed.value = a.id }, height = 48.dp, dot = T.agent(a.color), modifier = Modifier.testTag("shareFilter-${a.id}")) }
        }
        if (shown.isEmpty()) Text("No chat matches.", color = T.text3, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
        shown.forEach { r ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(T.small).clickable(role = Role.Button) { onPick(r) }
                    .padding(horizontal = 14.dp, vertical = 8.dp).testTag("share-pick-${r.agent.id}-${r.session.id}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Dot(T.agent(r.agent.color), 9.dp)
                Text(title(r), color = T.text, fontFamily = Inter, fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (r.session.pinned) Text("Pinned", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                if (agents.size > 1) Text(r.agent.name, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 110.dp))
            }
        }
    }
}

/** Each agent's rows as they were when it first had some: an agent whose list comes later adds its own below, and nothing shown moves. */
private class FirstOfEach(private val cap: Int) {
    private val agents = HashSet<String>()
    private val rows = ArrayList<app.talaria.ui.list.ChatRow>()
    fun take(more: List<app.talaria.ui.list.ChatRow>): List<app.talaria.ui.list.ChatRow> {
        val new = more.filter { it.agent.id !in agents }
        new.forEach { r -> if (rows.size < cap && rows.none { it.key == r.key }) rows += r }
        agents += new.map { it.agent.id }
        return rows.toList()
    }
}

/** A chat's title as shown: its address-free text, never blank (a title of only invisible characters). */
private fun title(r: app.talaria.ui.list.ChatRow) = app.talaria.links.WebAddress.plain(r.title).trim().ifBlank { "New chat" }.take(80)
