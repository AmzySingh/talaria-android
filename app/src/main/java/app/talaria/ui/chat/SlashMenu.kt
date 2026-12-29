package app.talaria.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Skill
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlin.math.roundToInt

data class SlashItem(val cmd: String, val desc: String, val kind: String)

val BUILT_IN_ITEMS = listOf(
    SlashItem("/new", "Start a new chat", "Command"),
    SlashItem("/model", "Change agent or model", "Command"),
    SlashItem("/stop", "Stop the current task", "Command"),
    SlashItem("/retry", "Send your last message again", "Command"),
    SlashItem("/title", "Rename this chat", "Command"),
    SlashItem("/branch", "Copy chat, end this one", "Command"),
)

/** What the menu shows, for the words it was worked out from. [reason]: why the command typed in full can't do anything now; [command] is that one. */
internal class SlashList(val draft: String, val items: List<SlashItem>, val command: SlashItem?, val reason: String?)

/** §7.9: the word the menu looks for, or null when there is none: only "/" and one word (with words after it the command is being written out). */
internal fun slashWord(draft: String): String? = draft.takeIf { it.startsWith("/") && ' ' !in it && '\n' !in it }

/** §7.9: the agent's skills first, then the app's commands but those that surely can't work now ([hidden]), filtered by what you've typed after "/". */
fun slashItems(draft: String, skills: List<Skill>, hidden: Set<String> = emptySet()): List<SlashItem> {
    val word = slashWord(draft) ?: return emptyList()
    // A skill with the name of a command of the app's can't be reached by it: that word is always the app's own.
    val own = skills.filter { s -> s.name.isNotBlank() && BUILT_INS.none { it.equals("/" + s.name, ignoreCase = true) } }.map { SlashItem("/" + it.name, it.description?.lineSequence()?.firstOrNull().orEmpty(), "Skill") }
    // A skill is found by any part of its name too, after those that begin with it (one letter would match nearly all).
    val inside = if (word.length > 2) own.filter { it.cmd.contains(word.drop(1), ignoreCase = true) } else emptyList()
    fun List<SlashItem>.begun() = filter { it.cmd.startsWith(word, ignoreCase = true) }
    return (own.begun() + inside + BUILT_IN_ITEMS.filter { it.cmd !in hidden }.begun()).distinctBy { it.cmd }
}

/** [hidden]: the commands that aren't listed, each with what it would say. Typed in full it stays the app's command, and says that. */
internal fun slashList(draft: String, skills: List<Skill>, hidden: Map<String, String>): SlashList {
    val command = BUILT_IN_ITEMS.firstOrNull { it.cmd in hidden && it.cmd.equals(draft, ignoreCase = true) }
    return SlashList(draft, slashItems(draft, skills, hidden.keys), command, command?.let { hidden[it.cmd] })
}

/**
 * HAND-13: the menu by the keys of a real keyboard. Up and Down move, Enter or Tab picks, Esc closes it until the words change. [look] is what the menu
 * would show at this moment (null: no menu): a key can come before the last letter typed is drawn.
 */
@Stable
internal class SlashKeys {
    var look: () -> SlashList? = { null }
    /** The rows have just changed by themselves: Enter would pick another one than was read. */
    var held: () -> Boolean = { false }
    var onPick: (SlashItem) -> Unit = {}
    private var used by mutableStateOf(false)
    /** Moved to with Up or Down, for these words only. */
    private var moved by mutableStateOf<Pair<String, String>?>(null)
    private var closed by mutableStateOf<String?>(null)
    private var wasOpen = false

    fun isClosed(draft: String) = closed == draft
    /** Other words: back to the top match, and open again. */
    fun onWords(draft: String) {
        if (closed != draft) closed = null; if (moved?.first != draft) moved = null
        val open = slashWord(draft) != null; if (wasOpen && !open) used = false; wasOpen = open // only as it closes: the "/" is known as a key before it is in the box
    }

    /** Did something here: until it is let go, its repeats are no new line in the box, nor in that of the chat it opened: there is one keyboard for all. */
    private companion object { var down: Int? = null }

    /** What Enter picks: the one moved to, else the command typed in full, else the first that begins with the words, before a skill that only holds them. */
    private fun target(l: SlashList): SlashItem? = l.items.firstOrNull { l.draft to it.cmd == moved } ?: l.command ?: l.items.firstOrNull { it.kind == "Command" && it.cmd.equals(l.draft, ignoreCase = true) }
        ?: l.items.firstOrNull { it.cmd.startsWith(l.draft, ignoreCase = true) } ?: l.items.firstOrNull()
    /** The row that is marked, once a key was used. */
    fun marked(l: SlashList): String? = if (used) target(l)?.cmd else null

    /** The row Up or Down came to, in words. */
    fun said(l: SlashList): String? = l.items.firstOrNull { l.draft to it.cmd == moved }?.let { it.cmd + ", " + it.desc }

    /** True: the key was the menu's, the box doesn't get it. */
    fun take(e: KeyEvent): Boolean {
        val n = e.nativeKeyEvent; val press = e.type == KeyEventType.KeyDown
        if (down == n.keyCode && (!press || n.repeatCount > 0)) { if (!press) down = null; return true }
        if (press) down = null
        if (!n.fromRealKeyboard()) return false
        if (press && n.unicodeChar > ' '.code) { if (n.unicodeChar == '/'.code || look() != null) used = true; return false }
        if (e.isCtrlPressed || e.isShiftPressed || e.isAltPressed || e.isMetaPressed) return false
        val l = look()?.takeIf { !isClosed(it.draft) } ?: return false
        when (e.key) {
            Key.DirectionUp, Key.DirectionDown -> {
                if (l.items.isEmpty()) return false
                if (press) {
                    val at = l.items.indexOfFirst { it.cmd == marked(l) }
                    moved = l.draft to l.items[(if (e.key == Key.DirectionDown) at + 1 else at - 1).coerceIn(l.items.indices)].cmd; used = true
                }
            }
            Key.Enter, Key.NumPadEnter, Key.Tab -> {
                val item = target(l) ?: return false
                if (press) { down = n.keyCode; used = true; if (!held() && n.repeatCount == 0) onPick(item) }
            }
            Key.Escape -> if (press) { down = n.keyCode; closed = l.draft }
            else -> return false
        }
        return true
    }
}

/**
 * Whether the menu's rows stand still: by where they are on the screen, whatever moved them. A list of causes would be missing the next card that is put
 * under the menu. What follows the owner's own letters (another list, the choices for a task as they come) is no surprise.
 */
@Stable
internal class RowsStand {
    private var words: String? = null
    /** Letters just typed, whose own movement isn't over. */
    private var own = true
    private var at: Pair<Int, Int>? = null
    private var moves by mutableIntStateOf(0)
    private var over by mutableIntStateOf(0)
    /** Read at the tap: true from the very frame in which they moved. */
    val moved get() = moves != over

    /** [top] and [height] of the part that shows: only a scroll by hand leaves both as they are. */
    fun onPlace(top: Int, height: Int) { val new = top to height; if (at != null && at != new && !own) moves++; at = new }

    /** [now]: the words the menu is for; null: no menu. */
    @Composable
    fun Follow(now: String?) {
        if (now != words) { words = now; own = true }
        if (now == null) at = null
        LaunchedEffect(this, now) { val from = withFrameNanos { it }; while (withFrameNanos { it } - from < OWN_NS) Unit; own = false }
        LaunchedEffect(this, moves) { if (moved) { delay(800); over = moves } }
    }
    /** Longer than a card takes to come or go ([Comes]). */
    private companion object { const val OWN_NS = 300_000_000L }
}

/** Not what an on-screen keyboard sends: that is marked as such, or comes from no keyboard at all. */
private fun android.view.KeyEvent.fromRealKeyboard() = flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD == 0 && isFromSource(android.view.InputDevice.SOURCE_KEYBOARD)

/** [marked]: the row Enter would pick; [said]: what a screen reader is told of it; [reason]: instead of "No matching command"; [held]: the rows have just moved by themselves, no tap counts. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SlashMenu(items: List<SlashItem>, marked: String? = null, reason: String? = null, held: Boolean = false, said: String? = null, onPick: (SlashItem) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val nameLimit = (maxWidth - 12.dp) * 0.42f
        Column(
            Modifier.fillMaxWidth().heightIn(max = 300.dp).background(T.raised, T.card).border(1.dp, T.logRule, T.card)
                .verticalScroll(rememberScrollState()).padding(6.dp).testTag("slashMenu"),
        ) {
            items.groupBy { it.kind }.forEach { (kind, section) ->
                Text(if (kind == "Skill") "Skills" else "Commands", color = T.text3, fontFamily = Inter, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp).semantics { heading() })
                section.forEach { c -> key(c.cmd) {
                    val into = remember { BringIntoViewRequester() }; val on = c.cmd == marked
                    LaunchedEffect(on, items) { if (on) into.bringIntoView() } // also when rows come above it
                    Row(
                        Modifier.fillMaxWidth().bringIntoViewRequester(into).heightIn(min = 48.dp).clip(T.small)
                            // Marked by its edge too, not by its ground alone.
                            .then(if (on) Modifier.background(T.surface3).border(1.dp, T.lineTap, T.small).semantics { stateDescription = "Selected" } else Modifier)
                            .clickable(enabled = !held, role = Role.Button) { onPick(c) }
                            .padding(horizontal = 10.dp, vertical = 8.dp).testTag("slash-${c.cmd}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(c.cmd, style = TextStyle(fontFamily = Mono, fontSize = 13.5.sp, color = T.gold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = nameLimit))
                        Text(c.desc, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                    }
                } }
            }
            if (reason != null || items.isEmpty()) Text(reason ?: "No matching command", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
        }
        // The focus stays in the box. One spot that is always there, also as the rows scroll: a change in it is read out, a row that has only just been marked might not be.
        Box(Modifier.fillMaxWidth().height(1.dp).testTag("slashSaid").semantics { liveRegion = LiveRegionMode.Polite; if (said != null) contentDescription = said })
    }
}

/**
 * The menu over the message box, for the words in it. [look] is what it would show at this moment; null: none. [onPick]: also whether a key picked it. The keys are
 * the box's, which hands them to [keys] first.
 */
@Composable
internal fun SlashOverBox(draft: String, look: () -> SlashList?, keys: SlashKeys, rows: RowsStand, modifier: Modifier, onPick: (SlashItem, byKey: Boolean) -> Unit) {
    val slash = look()
    // What comes or goes by itself moves the rows under a finger: for the usual moment no tap counts, nor Enter. Another list, or the same one somewhere else.
    val held by pausedAfter(slash?.items?.map { it.cmd } to slash?.reason, own = draft to (slash != null))
    rows.Follow(slash?.draft)
    fun moved() = held || rows.moved
    keys.onWords(draft)
    keys.look = look; keys.held = ::moved; keys.onPick = { onPick(it, true) }
    // [ChatAndBox] measures the box and its controls first. A wrapped menu scrolls in the room left above them.
    if (slash != null && !keys.isClosed(slash.draft)) Box(modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp).onGloballyPositioned { rows.onPlace(it.positionInWindow().y.roundToInt(), it.size.height) }) {
        SlashMenu(slash.items, keys.marked(slash), slash.reason, moved(), keys.said(slash)) { if (!moved()) onPick(it, false) }
    }
}
