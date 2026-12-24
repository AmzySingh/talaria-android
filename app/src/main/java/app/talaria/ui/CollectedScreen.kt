package app.talaria.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.SharedText
import app.talaria.attach.RawFile
import app.talaria.attach.Reader
import app.talaria.attach.Refused
import app.talaria.chat.Playbook
import app.talaria.data.Captured
import app.talaria.data.Collected
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What is kept in Notes (null until read) and the time it is shown by. Review r1: read again when the app comes back, and whenever
 * what shows next changes (one runs out, or a day goes), also while the screen stays open: what has run out goes from the list and the disk.
 */
@Composable
internal fun notesNow(graph: AppGraph): Pair<List<Captured>?, Long> {
    val toaster = LocalToaster.current
    val items = graph.collected.items.collectAsState().value
    val kept = items.orEmpty()
    val returns by graph.returns.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val now = remember(kept, tick, returns) { graph.collected.now() }
    LaunchedEffect(returns) { try { graph.collected.load() } catch (_: java.io.IOException) { toaster.show("Couldn't read your notes. They have been kept.") } }
    LaunchedEffect(kept, tick) {
        delay(Collected.nextChange(kept, graph.collected.now()) ?: return@LaunchedEffect)
        if (kept.any { graph.collected.now() >= it.atMs + Collected.KEEP_MS }) try { graph.collected.load() } catch (_: java.io.IOException) { }
        tick += 1
    }
    return items to now
}

/** The questions saved to ask again, of the agents there are; null until read. */
@Composable
internal fun savedQuestions(graph: AppGraph, agents: List<app.talaria.data.AgentConfig>): List<Playbook>? =
    graph.store.playbooks.collectAsState(initial = null).value?.filter { q -> agents.any { it.id == q.agentId } }

/**
 * 1.12.0 (#195): Saved: Notes, Answers (every agent's) and Questions, each its own store on the phone. An answer opened in full
 * covers the tabs, and Back goes to its list. [onChat]: an answer's chat; [onQuestion]: a saved question's form.
 *
 * Notes is 1.11.1's (#118) Pocket inbox. On top, a quick capture: a note, or a photo with the phone's camera app (no permission of
 * ours), with no agent to choose. Below, what was kept (notes, photos, links shared from other apps), each for a week, or until removed ("Keep it", 1.12.1). Pick
 * some, "Use in a chat", choose the chat as for a share: they land in its box, and nothing goes until the owner sends it.
 * [capture]: opened from the Capture tile, ready to type; [asks]: the tile tapped again while it is open, ready again.
 * What is picked is [screen]'s: a chat can open over it and go back. What is typed is [app.talaria.data.Collected.jot], until saved. [onPhoto]: the camera, which is the app's ([keepPhoto]), so a photo outlives this screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CollectedScreen(graph: AppGraph, screen: Screen.Collected, onPhoto: () -> Unit, onBack: () -> Unit, onChat: (agentId: String, sessionId: String) -> Unit, onQuestion: (Playbook) -> Unit) {
    val toaster = LocalToaster.current
    val (items, now) = notesNow(graph)
    val damaged by graph.collected.damaged.collectAsState()
    val capture = screen.capture; val asks = screen.asks
    var picked by screen::picked
    var saving by remember { mutableStateOf(false) }
    val kept = items.orEmpty()
    // What has gone meanwhile (run out, removed) is no longer picked.
    val chosen = kept.filter { it.id in picked && now < it.atMs + Collected.KEEP_MS }

    fun keep(done: () -> Unit = {}, after: () -> Unit = {}, what: suspend () -> Unit) = keep(graph, toaster, done, after, what)
    /** KEEP-7: these stay until they are removed. */
    fun keepLonger(ids: Set<String>) = keep({ toaster.show("Kept until you remove ${if (ids.size == 1) "it" else "them"}.") }) { graph.collected.keep(ids) }
    /** Asked about first: what is kept here may be nowhere else. */
    var removing by remember { mutableStateOf<Set<String>?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(capture, asks) { if ((capture || asks > 0) && screen.tab == SavedTab.Notes) runCatching { focus.requestFocus() } }

    val agents by graph.agents.collectAsState()
    val answers = savedAnswers(graph, agents)
    val questions = savedQuestions(graph, agents)
    // On its screen only while it is there: removed (or its agent was), its list shows again.
    val open = screen.answer?.let { (a, id) -> answers.list?.firstOrNull { it.agent.id == a && it.pin.id == id } }
    LaunchedEffect(answers.list, open) { if (answers.list != null && open == null) screen.answer = null }
    if (screen.answer != null && answers.list == null) return Box(Modifier.fillMaxSize().background(T.bg)) // back from its chat: not the list for a moment
    if (open != null) return SavedAnswerView(graph, open, onClose = { screen.answer = null }, onChat = { onChat(open.agent.id, open.pin.sessionId) })

    // Review r1: the keyboard pushes the screen up (edge to edge), so the buttons stay above it.
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().imePadding().testTag("collected")) {
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text("Saved", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        SavedTabs(screen.tab, listOf(items?.count { now < it.atMs + Collected.KEEP_MS }, answers.list?.size, questions?.size)) { screen.tab = it; graph.savedTab = it }
        if (screen.tab == SavedTab.Answers) AnswersPane(screen, agents, answers)
        if (screen.tab == SavedTab.Questions) QuestionsPane(agents, questions, onQuestion)
        if (screen.tab != SavedTab.Notes) return@Column
        val short = roomDown() < 500 || WindowInsets.isImeVisible // then this scrolls with the notes, or hardly any room is left for them and the buttons
        val about: @Composable () -> Unit = { Text("Kept on this phone, encrypted, for $KEEP_DAYS days. Nothing is sent from here.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = if (short) 8.dp else 0.dp)) }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Review r1: a long note scrolls inside its box, which grows only so far: Save stays on the screen.
            Box(Modifier.fillMaxWidth().heightIn(min = 76.dp, max = 180.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).padding(horizontal = 14.dp, vertical = 12.dp)) {
                // The box's own name says it: read out once, not twice (review r1).
                if (graph.collected.jot.isEmpty()) Text("Jot something down", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.clearAndSetSemantics { })
                BasicTextField(graph.collected.jot, { graph.collected.jot = it }, textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Jot something down" }.testTag("captureNote"))
            }
            ButtonRow {
                // Once per tap: a second tap while it is being kept doesn't keep it twice (review r1).
                PillButton("Save note", {
                    val text = graph.collected.jot; saving = true
                    keep({ if (graph.collected.jot == text) graph.collected.jot = ""; toaster.show("Kept for ${KEEP_DAYS} days.") }, after = { saving = false }) { graph.collected.addNote(text) }
                }, filled = true, fill = T.gold, enabled = graph.collected.jot.isNotBlank() && !saving, modifier = Modifier.testTag("captureSave"))
                PillButton("Take a photo", onPhoto, modifier = Modifier.testTag("capturePhoto"))
            }
            if (!short) about()
        }
        LazyColumn(Modifier.weight(1f).testTag("collectedList"), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
            if (short) item { about() }
            if (damaged) item { Text("Some notes couldn't be read. They have been kept.", color = T.fail, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) }
            if (items != null && kept.isEmpty() && !damaged) item {
                Text("No notes yet. Notes, photos and links you save for later show here.", color = T.text3, fontFamily = Inter, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp))
            }
            items(kept.asReversed(), key = { it.id }) { c ->
                CollectedRow(graph, c, c.id in picked, now, onKeep = { keepLonger(setOf(c.id)) }) { on -> picked = if (on) picked + c.id else picked - c.id }
            }
        }
        if (chosen.isNotEmpty()) Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GoldButton("Use ${if (chosen.size == 1) "1 thing" else "${chosen.size} things"} in a chat", {
                val words = Collected.words(chosen)
                if (words.length > app.talaria.Share.MAX) return@GoldButton toaster.show("That's too much text for one message. Pick fewer.")
                // As for a share: the owner chooses the chat, it lands in its box, and they send it.
                graph.shared.value = SharedText(words, collected = chosen.filter { it.kind == Captured.Kind.Photo }.map { it.id })
            }, modifier = Modifier.testTag("collectedUse"))
            val ending = chosen.filterNot { it.kept }.map { it.id }.toSet() // any day, not only on the last two
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val each = if (ending.isNotEmpty() && roomAcross() >= 320) Modifier.weight(1f) else Modifier.fillMaxWidth()
                if (ending.isNotEmpty()) PillButton(if (ending.size == 1) "Keep it" else "Keep them", { keepLonger(ending) }, modifier = each.testTag("collectedKeep"), height = 48.dp)
                PillButton("Remove", { removing = chosen.map { it.id }.toSet() }, modifier = each.testTag("collectedRemove"), height = 48.dp)
            }
        }
    }
    removing?.let { ids ->
        ConfirmDialog("Remove ${if (ids.size == 1) "1 thing" else "${ids.size} things"}?", "They can't be brought back.".takeIf { ids.size > 1 } ?: "It can't be brought back.", "Remove",
            onConfirm = { removing = null; keep({ picked = picked - ids }) { graph.collected.remove(ids) } }, onDismiss = { removing = null }, destructive = true)
    }
}

/** The square that is ticked, at the start of a row. */
@Composable
internal fun TickBox(on: Boolean) = Box(Modifier.size(22.dp).clip(T.small).border(1.5.dp, if (on) T.gold else T.lineStrong, T.small).background(if (on) T.gold else androidx.compose.ui.graphics.Color.Transparent), contentAlignment = Alignment.Center) {
    if (on) StrokeIcon(Ico.check, T.onGold, 14.dp)
}

/** One note, photo or link. [onKeep]: "Keep it" beside it on its last two days; null: not offered here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CollectedRow(graph: AppGraph, c: Captured, on: Boolean, now: Long, onKeep: (() -> Unit)? = null, onPick: (Boolean) -> Unit) {
    val days = c.daysLeft(now)
    val left = when { c.kept -> "Kept"; days == 0 -> "Gone today"; days == 1 -> "Gone tomorrow"; else -> "$days days left" }
    val offered = onKeep != null && !c.kept && days <= 1
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(T.small).background(if (on) T.goldTint else androidx.compose.ui.graphics.Color.Transparent)
            .toggleable(on, role = Role.Checkbox, onValueChange = onPick).padding(horizontal = 12.dp, vertical = 8.dp).testTag("collected-${c.id}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TickBox(on)
        if (c.kind == Captured.Kind.Photo) {
            val thumb by produceState<ImageBitmap?>(null, c.id) { value = withContext(Dispatchers.IO) { thumbnail(graph.collected.photoBytes(c.id)) } }
            Box(Modifier.size(56.dp).clip(T.small).background(T.surface)) {
                thumb?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(when (c.kind) { Captured.Kind.Photo -> "Photo"; Captured.Kind.Note -> c.text; Captured.Kind.Link -> c.text }, color = T.text, fontFamily = Inter, fontSize = 15.sp,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            FlowRow {
                Text(listOfNotNull(if (c.kind == Captured.Kind.Link) "Shared" else null, left, if (offered) "" else null).joinToString(" · "), color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, modifier = Modifier.align(Alignment.CenterVertically))
                if (offered) Text("Keep it", color = T.gold, fontFamily = Inter, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Keep it until you remove it") { onKeep?.invoke() }
                        .semantics { contentDescription = "Keep it: ${if (c.kind == Captured.Kind.Photo) "photo" else c.text.take(40)}" }.wrapContentHeight().padding(end = 8.dp).testTag("keepIt-${c.id}"))
            }
        }
    }
}

/** Off the screen's lifetime: leaving straight after Save still keeps it. Refused or not saved, the owner is told why. */
private fun keep(graph: AppGraph, toaster: Toaster, done: () -> Unit = {}, after: () -> Unit = {}, what: suspend () -> Unit) = graph.scope.launch {
    try { what(); done() } catch (e: IllegalArgumentException) { toaster.show(e.message ?: "That couldn't be kept.") } catch (e: java.io.IOException) { toaster.show(e.message ?: "That couldn't be kept.") }
    finally { after() }
}

/** A photo the camera app wrote for Collected: made small, stripped, kept; its file deleted once read, whatever happens. */
fun keepPhoto(graph: AppGraph, toaster: Toaster, f: java.io.File) = keep(graph, toaster, { toaster.show("Photo saved for ${KEEP_DAYS} days.") }) {
    val jpeg = try { withContext(Dispatchers.IO) { app.talaria.attach.CameraFiles.taking(f) { Reader.picture(RawFile("photo.jpg", it.inputStream().use { s -> Reader.capped(s) })) } } }
        catch (e: Refused) { throw IllegalArgumentException(e.words) }
    graph.collected.addPhoto(jpeg)
}

/** Small, for the list only: never kept anywhere. */
private fun thumbnail(bytes: ByteArray?): ImageBitmap? = bytes?.let {
    runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })?.asImageBitmap() }.getOrNull()
}

private const val KEEP_DAYS = (Collected.KEEP_MS / 86_400_000L).toInt()
