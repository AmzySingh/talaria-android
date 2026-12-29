package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.data.BoardPin
import app.talaria.data.PinStore
import app.talaria.markdown.MarkdownView
import app.talaria.ui.common.*
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the answer under this provider may be pinned, with its own source reference. */
val LocalPin = compositionLocalOf<((String) -> Unit)?> { null }
object PinItem

/** 1.12.1 (KEEP-9): "Add details" on an answer that is saved already: a group and a reminder, both if wanted. */
@Composable
internal fun PinDetailsSheet(pins: PinStore, agent: String, pin: BoardPin, onDismiss: () -> Unit) {
    val toaster = LocalToaster.current
    var name by remember { mutableStateOf(pin.board) }
    var days by remember { mutableStateOf(pin.days?.toString().orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var known by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(pins, agent) {
        try { known = pins.cards(agent).map { it.board }.filter { it.isNotEmpty() }.distinct() }
        catch (e: java.io.IOException) { error = e.message }
    }
    val scope = rememberCoroutineScope()
    Sheet(onDismiss = { if (!saving) onDismiss() }, scrolls = true) {
        PinHeading("Add details")
        Text("Saved on this phone", color = T.text, fontFamily = Inter, fontSize = 16.sp)
        Text("This copy stays even if its source chat changes or disappears. It is removed with this agent.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        Field("Group (optional)", name, { if (!saving) name = it }, Modifier.testTag("pinBoardName"), placeholder = "Home infrastructure")
        if (known.isNotEmpty()) ButtonRow(Modifier.padding(top = 8.dp)) {
            known.forEach { board -> SelectChip(board, name == board, { if (!saving) name = board }) }
        }
        Spacer(Modifier.height(12.dp))
        val n = days.trim().toIntOrNull()?.takeIf { it in 1..3650 }
        val at = n?.let { pin.copy(days = it).dueAt(System.currentTimeMillis()) } // counted from when it was saved or last checked, so the day is said
        val whenDue = when { at == null -> "When it's time, Saved says so."; at > System.currentTimeMillis() -> "On ${app.talaria.ui.savedDay(at)}, Saved says so."; else -> "${app.talaria.ui.savedDay(at)} has passed, so Saved says so at once." }
        Field("Check again after how many days? (optional)", days, { if (!saving) days = it }, Modifier.testTag("pinDays"), keyboard = KeyboardType.Number, hint = "$whenDue Nothing is checked or sent automatically.")
        error?.let { Text(it, color = T.fail, fontFamily = Inter, modifier = Modifier.padding(vertical = 8.dp)) }
        PillButton(if (saving) "Saving…" else "Save", enabled = !saving, onClick = {
            if (saving) return@PillButton
            when {
                name.trim().length > 80 -> error = "Use a group name of up to 80 characters."
                days.isNotBlank() && n == null -> error = "Use a whole number from 1 to 3650, or leave it empty."
                else -> {
                    saving = true; error = null
                    scope.launch {
                        try { pins.details(agent, pin.id, name, n); onDismiss(); toaster.show("Details saved") }
                        catch (e: java.io.IOException) { error = e.message ?: "Couldn't save this answer." }
                        catch (e: IllegalArgumentException) { error = e.message }
                        finally { saving = false }
                    }
                }
            }
        }, modifier = Modifier.padding(top = 12.dp))
        // Exactly what was saved, including tables and checklists. No shortened copy is silently substituted.
        Text("What was saved", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() })
        MarkdownView(pin.text)
    }
}

@Composable
internal fun PinboardsSheet(pins: PinStore, agent: String, onDismiss: () -> Unit, onSource: (String) -> Unit, onFollowUp: (String) -> Unit) {
    var all by remember { mutableStateOf<List<BoardPin>?>(null) }
    var damaged by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pins, agent, retry) {
        error = null
        try { pins.watchShelf(agent).collect { all = it.pins; damaged = it.damaged } }
        catch (e: java.io.IOException) { error = e.message ?: "Couldn't read these saved answers." }
    }
    // The change that failed, for "Try again"; null: it was the reading.
    var undone by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    fun change(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { work(); if (undone != null) { undone = null; error = null; retry++ } } catch (e: java.io.IOException) { undone = work; error = e.message } finally { busy = false } }
    }
    // KEEP-8: said on the card itself: a toast would lie under this sheet. By the card: what was done; and why something wasn't (true: it failed).
    val checked = remember { mutableStateMapOf<String, PinStore.Checked>() }
    val said = remember { mutableStateMapOf<String, Pair<String, Boolean>>() }
    fun tell(id: String, work: suspend () -> Unit) {
        if (busy) return
        busy = true; said.remove(id)
        scope.launch { try { withContext(NonCancellable) { work() } } catch (e: java.io.IOException) { said[id] = (e.message ?: "Couldn't save that change.") to true } finally { busy = false } }
    }
    var removing by remember { mutableStateOf<String?>(null) }
    // The copy may be all that is left of its chat.
    removing?.let { id -> ConfirmDialog("Remove this saved answer?", "This saved copy goes for good. This can't be undone.", "Remove",
        onConfirm = { removing = null; change { pins.remove(agent, id) } }, onDismiss = { removing = null }, destructive = true) }
    val now = rememberNow(!LocalLocked.current)
    Sheet(onDismiss = onDismiss, scrolls = true) {
        PinHeading("Saved answers")
        Text("Saved copies for this agent", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        if (all == null && error == null) Text("Loading…", color = T.text3)
        error?.let { Text(it, color = T.fail); PillButton("Try again", { val u = undone; if (u != null) change(u) else retry++ }, enabled = !busy) }
        if (damaged) Text(SOME_UNREAD, color = T.fail, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        val cards = remember(all) { all.orEmpty().map { it.shown() } } // #185: copy, TalkBack labels and the follow-up read without markers
        if (all != null && cards.isEmpty()) Text("Nothing saved yet. Under an answer, tap More, then Save answer. Or select some words and choose Save.", color = T.text3, fontFamily = Inter, modifier = Modifier.padding(vertical = 12.dp))
        val boards = cards.map { it.board }.distinct()
        val selected = chosen?.takeIf { it in boards } ?: boards.firstOrNull()
        ButtonRow(Modifier.padding(vertical = 12.dp)) {
            if (boards != listOf("")) boards.forEach { board -> SelectChip(board.ifEmpty { "No group" }, selected == board, { chosen = board }) }
        }
        cards.filter { it.board == selected }.forEachIndexed { i, card -> key(card.id) {
            val due = card.due(now)
            val preview = pinPreview(card.text)
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).background(T.surface, T.card).border(1.dp, T.lineCard, T.card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Saved copy · ${java.text.DateFormat.getDateInstance().format(java.util.Date(card.savedAtMs))}${card.checkedAtMs?.let { " · checked ${java.text.DateFormat.getDateInstance().format(java.util.Date(it))}" }.orEmpty()}", color = T.text3, fontFamily = Inter, fontSize = 12.sp)
                // Fade only the copy, so its explanation and buttons remain clear and usable.
                Box(Modifier.alpha(copyAlpha(due)).testTag("boardCopy-${card.id}")) { MarkdownView(card.text) }
                Text("Source may have changed or become unavailable", color = T.text3, fontFamily = Inter, fontSize = 12.sp)
                card.days?.let { d -> Text(if (due) "Time to check again" else "Check again in $d ${if (d == 1) "day" else "days"} from ${if (card.checkedAtMs == null) "saving" else "checking"}", color = if (due) T.amber else T.text3, fontFamily = Inter, fontSize = 13.sp) }
                ButtonRow {
                    PillButton("Open its chat", { onSource(card.sessionId) })
                    if (due) PillButton("Still right", { tell(card.id) { pins.stillRight(agent, card)?.let { checked[card.id] = it } } }, Modifier.semantics { contentDescription = "Still right: $preview" }.testTag("stillRight-${card.id}"), enabled = !busy, height = 48.dp)
                    if (due) PillButton("Prepare follow-up request", { onFollowUp(card.followUp()) }, enabled = !busy)
                    if (i > 0) PillButton("Move up", { change { pins.moveUp(agent, card.id) } }, Modifier.semantics { contentDescription = "Move up: $preview" }, enabled = !busy)
                    PillButton("Remove answer", { removing = card.id }, Modifier.semantics { contentDescription = "Remove answer: $preview" }, enabled = !busy)
                }
                val done = checked[card.id]?.takeIf { !due }
                val words = said[card.id] ?: done?.let { app.talaria.ui.checkedWords(it) to false }
                words?.let { (text, bad) -> Text(text, color = if (bad) T.fail else T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                if (done != null) PillButton("Undo", { tell(card.id) { if (!pins.undo(agent, done)) said[card.id] = app.talaria.ui.CHANGED_SINCE to false; checked.remove(card.id) } }, enabled = !busy, height = 48.dp, modifier = Modifier.testTag("undoRight-${card.id}"))
            }
        } }
    }
}

/** #195: some copies of an agent's couldn't be read; the others show. */
internal const val SOME_UNREAD = "Some of these saved answers couldn't be read. They have been kept."

/** How pale a pinned copy is once it is due for another look: never so pale that it can't be read. */
internal fun copyAlpha(due: Boolean) = if (due) T.palette.fade else 1f

@Composable
private fun PinHeading(text: String) {
    Text(text, color = T.text, fontFamily = Inter, fontSize = 20.sp, modifier = Modifier.padding(bottom = 12.dp).semantics { heading() })
}

internal fun pinPreview(text: String): String {
    val flat = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty().replace(Regex("\\s+"), " ")
    return if (flat.length <= 40) flat else app.talaria.history.StepOutput.clip(flat, 40).trimEnd() + "…"
}
