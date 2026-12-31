package app.talaria.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay

data class ToastMsg(val text: String, val action: String? = null, val onAction: (() -> Unit)? = null, val id: Long = System.nanoTime(),
                    /** Archived chats: how to bring back each of those this one message is about. */
                    val undos: List<() -> Unit> = emptyList(),
                    /** One of those Undos was tapped and failed: what was said of it. It is offered for longer then. */
                    val failed: String? = null,
                    /** WRITE-9: the removed words this one message is about. */
                    val removed: List<app.talaria.chat.Removed> = emptyList(),
                    /** The small picture before its words, and that what it says happened just now. */
                    val mark: ToastMark? = null, val news: JustNow? = null)

/** Short messages. One with an action (Undo) has its own place, so a plain one can't take it away. */
class Toaster : app.talaria.chat.Messages {
    var plain by mutableStateOf<ToastMsg?>(null)
        private set
    var pending by mutableStateOf<ToastMsg?>(null)
        private set
    /** Something that must be read in full: a small dialog with OK. */
    var notice by mutableStateOf<String?>(null)
        private set
    /** Top edges (px in the window) of what toasts must stay above: New chat, the cards, chips and box of a chat. */
    internal val floors = mutableStateMapOf<Any, Float>()

    /** WRITE-9: removed words exist nowhere but behind their Undo. Until its time is over nothing takes its place: another message with a button is said without it, and an Undo comes [after]. */
    private val wordsWait get() = !pending?.removed.isNullOrEmpty()

    /** An Undo that "Removed" stands in the place of: shown once that is over. A saved question is deleted without asking, so nothing else brings it back. */
    private var after: ToastMsg? = null

    override fun show(text: String, action: String?, onAction: (() -> Unit)?) = show(text, action, null, onAction)

    private fun show(text: String, action: String?, mark: ToastMark?, onAction: (() -> Unit)?, news: JustNow? = null) {
        if (wordsWait && action == "Undo") after = ToastMsg(text, action, onAction)
        if (action == null || wordsWait) {
            plain = ToastMsg(text, mark = mark, news = news)
        } else {
            pending = ToastMsg(text, action, onAction, mark = mark, news = news)
            plain = null
        }
    }

    /** An answer is with the saved ones. [now]: it was put there just now, not by the first half of a double tap. */
    fun answerSaved(now: Boolean, action: String? = null, onAction: (() -> Unit)? = null) =
        show("Saved", action, ToastMark.Bookmark, onAction, if (now) JustNow() else null)
    /** It is on the clipboard. */
    fun copied() = show("Copied", null, ToastMark.Paper, null, JustNow())

    /**
     * "Chat archived" with Undo. While one still shows, the next joins it instead of taking its place, and Undo brings them all back.
     * [failed]: that Undo didn't work, and why; it is offered again, also after "Removed".
     */
    fun archived(failed: String? = null, undo: () -> Unit) {
        if (!wordsWait) { pending = archived(pending, failed, undo); plain = null; return }
        plain = ToastMsg(failed ?: ARCHIVED)
        // A question that was deleted has nothing else to bring it back; a chat can be brought back elsewhere.
        if (failed != null && after?.undos?.isEmpty() != true) after = archived(after, failed, undo)
    }
    private fun archived(before: ToastMsg?, failed: String?, undo: () -> Unit): ToastMsg {
        val had = before?.takeIf { it.undos.isNotEmpty() }
        val all = (had?.undos.orEmpty() + undo).distinct() // one that fails at once comes back while its toast is still up
        val why = if (had?.failed == null || had.failed == failed) failed else ARCHIVED
        return ToastMsg(if (all.size > 1 && (why == null || why == ARCHIVED)) "${all.size} chats archived" else why ?: ARCHIVED, "Undo", { all.forEach { it() } }, undos = all, failed = why)
    }

    override fun removed(what: List<app.talaria.chat.Removed>, undo: (List<app.talaria.chat.Removed>) -> Unit) {
        val all = (pending?.removed.orEmpty() + what).distinct().sortedBy { it.nr } // an Undo that fails at once comes back while its toast is still up
        pending?.takeIf { it.action == "Undo" && (it.undos.isEmpty() || it.failed != null) && it.removed.isEmpty() }?.let { after = it }
        pending = ToastMsg(if (all.size == 1) "Removed" else "${all.size} messages removed", "Undo", { undo(all) }, removed = all); plain = null
    }

    override fun explain(text: String) { plain = null; notice = text }
    override val actionShown: Boolean get() = pending != null

    fun dismiss(id: Long) { if (plain?.id == id) plain = null; if (after?.id == id) after = null; if (pending?.id == id) { pending = after; after = null } }
    fun closeNotice() { notice = null }

    companion object {
        const val ACTION_MS = 8_000L
        /** An Undo that failed: longer than an agent takes to start again. */
        const val FAILED_MS = 60_000L
        const val ARCHIVED = "Chat archived"
        /** Long enough to read: more for longer text. */
        fun plainMs(text: String) = if (text.length <= 30) 2_200L else 3_800L
    }
}

val LocalToaster = staticCompositionLocalOf { Toaster() }

/** Toasts stay above this element. */
fun Modifier.toastFloor(): Modifier = composed {
    val toaster = LocalToaster.current
    val key = remember { Any() }
    DisposableEffect(toaster) { onDispose { toaster.floors.remove(key) } }
    onGloballyPositioned { c -> if (c.isAttached) c.boundsInRoot().let { if (it.height > 0) toaster.floors[key] = it.top else toaster.floors.remove(key) } }
}

/** The mock-up's light toast: one line where it fits, at most two, above whatever the screen needs at its bottom. */
@Composable
fun ToastHost(toaster: Toaster, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val insets = with(density) { maxOf(WindowInsets.ime.getBottom(this), WindowInsets.navigationBars.getBottom(this)).toDp() }
    // Nothing is shown, or read out, over the lock screen. It waits.
    if (!LocalLocked.current) BoxWithConstraints(modifier.fillMaxSize()) {
        val height = constraints.maxHeight
        val above = toaster.floors.values.minOrNull()?.let { top -> with(density) { (height - top).toDp() } } ?: (insets + 16.dp)
        // Never below that edge, even when a tall card leaves little more than the title bar: then one line, one toast.
        val room = maxHeight - above - 8.dp
        val tight = room < 116.dp
        // Why an Undo failed, in large text, needs a third line, where there is room for it.
        val three = room >= with(density) { 57.sp.toDp() } + 18.dp
        Box(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = (above + 8.dp).coerceIn(0.dp, maxOf(0.dp, maxHeight - 48.dp))), contentAlignment = Alignment.BottomCenter) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!tight || toaster.pending == null) Toast(toaster, toaster.plain, if (tight) 1 else 2)
                Toast(toaster, toaster.pending, if (tight) 1 else if (three && toaster.pending?.failed != null) 3 else 2)
            }
        }
    }
    val notice = toaster.notice
    if (notice != null && !LocalLocked.current) AlertDialog(
        onDismissRequest = toaster::closeNotice,
        containerColor = T.raised, textContentColor = T.text, shape = T.card,
        text = { Text(notice, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.testTag("notice")) },
        confirmButton = { TextButton(onClick = toaster::closeNotice) { Text("OK", color = T.gold, fontFamily = Inter, fontWeight = FontWeight.SemiBold) } },
    )
}

@Composable
private fun Toast(toaster: Toaster, msg: ToastMsg?, lines: Int) {
    val a11y = LocalAccessibilityManager.current
    LaunchedEffect(msg?.id) {
        if (msg == null) return@LaunchedEffect
        val ms = if (msg.failed != null) Toaster.FAILED_MS else if (msg.action != null) Toaster.ACTION_MS else Toaster.plainMs(msg.text)
        delay(a11y?.calculateRecommendedTimeoutMillis(ms, containsIcons = false, containsText = true, containsControls = msg.action != null) ?: ms)
        toaster.dismiss(msg.id)
    }
    // Keeps showing its words while it fades out.
    var last by remember { mutableStateOf(msg) }
    if (msg != null) last = msg
    val enter = if (last?.mark != null) EnterTransition.None else fadeIn() + slideInVertically { it / 3 }
    AnimatedVisibility(visible = msg != null, enter = enter, exit = fadeOut()) {
        val m = last ?: return@AnimatedVisibility
        var cut by remember(m.id) { mutableStateOf(false) }
        Row(
            Modifier.widthIn(max = 380.dp).clip(RoundedCornerShape(16.dp)).background(T.text)
                .then(if (cut && m.action == null) Modifier.clickable(onClickLabel = "Read it all") { toaster.explain(m.text) } else Modifier)
                .semantics { liveRegion = LiveRegionMode.Polite }.testTag(if (m.action != null) "toastAction" else "toast"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The text gives way, never the action: it is measured after it and takes only what is left.
            val words: @Composable (Modifier) -> Unit = { room ->
                Text(
                    m.text, color = T.bg, fontFamily = Inter, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium,
                    maxLines = lines, overflow = TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow },
                    modifier = room.padding(start = PAD, end = if (m.action != null) 4.dp else 16.dp, top = 9.dp, bottom = 9.dp)
                        .semantics { contentDescription = m.text }.testTag("toastText"),
                )
            }
            val room = Modifier.weight(1f, fill = false)
            if (m.mark == null) words(room) else Marked(m.mark, m.news, room) { words(Modifier) }
            if (m.action != null) Box(
                Modifier.heightIn(min = 48.dp).widthIn(min = 64.dp).clickable(role = Role.Button) { m.onAction?.invoke(); toaster.dismiss(m.id) }.padding(horizontal = 14.dp).testTag("toastButton"),
                contentAlignment = Alignment.Center,
            ) { Text(m.action, color = T.bg, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, modifier = Modifier.testTag("toastLabel")) }
        }
    }
}
