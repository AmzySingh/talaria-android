package app.talaria.ui.list

// #193: what is going on, gathered at the top of the chat list, and what each row says about it. No Compose here.

import app.talaria.api.Prompt
import app.talaria.data.Ending
import app.talaria.run.Conn
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.askWords
import app.talaria.run.asksOwner
import app.talaria.run.rowWords
import app.talaria.run.waitsForOwner
import app.talaria.ui.chat.liveLineText

/** NOW's own order: who waits for you, what couldn't finish, what finished without an answer of yours (#145), what finished and wasn't read, what is being worked on. */
enum class NowGroup { Waiting, Failed, Missed, Finished, Working }

/** What a chat's row knows of its task: the one going on, else how the last one ended if nobody has read it. */
data class Doing(val run: RunUi? = null, val ending: Ending? = null) {
    /** Hermes restarted under it: over, though the app keeps it until the owner says Continue. */
    val lost: Boolean get() = run != null && run.outcome == null && run.phase == RunPhase.Unknown
    /** It asked, whether or not the phone hears it right now: a dropped connection doesn't move the row. */
    val asked: Boolean get() = run != null && run.outcome == null && waitsForOwner(run)

    /**
     * Where in NOW, and in what order there (lowest first); null: in the chat's own place. Only facts that change when a task
     * starts, asks, is answered or ends: nothing it does in between moves a row.
     */
    fun now(nowMs: Long): Pair<NowGroup, Long>? = when {
        run != null -> if (lost) NowGroup.Failed to -run.startedAtMs else if (asked) NowGroup.Waiting to run.prompts.minOf { it.receivedAtMs } else NowGroup.Working to run.startedAtMs
        ending == null || nowMs - ending.atMs >= Ending.NEWS_MS -> null
        else -> (if (ending.how == Ending.How.Failed) NowGroup.Failed else if (ending.missed) NowGroup.Missed else NowGroup.Finished) to -ending.atMs
    }
}

/** One chat in the list, and where it stands. */
data class Placed(val row: ChatRow, val section: Section, val group: NowGroup? = null) { val key: String get() = row.key }

/** Every chat once: those NOW is about first, then as they were. */
internal fun place(rows: List<ChatRow>, doing: (ChatRow) -> Doing, nowMs: Long = System.currentTimeMillis(), today: java.time.LocalDate = java.time.LocalDate.now()): List<Placed> {
    val now = rows.mapNotNull { r -> doing(r).now(nowMs)?.let { (g, at) -> Triple(Placed(r, Section.Now, g), at, r.key) } }
        .sortedWith(compareBy({ it.first.group }, { it.second }, { it.third })).map { it.first }
    val taken = now.mapTo(HashSet()) { it.key }
    return now + rows.filter { it.key !in taken }.map { Placed(it, ChatListModel.section(it.session, today)) }.sortedBy { it.section }
}

/** The order the list shows. While it is held (a finger down, the list moving) nothing on it changes places. */
internal class NowOrder {
    private var last: List<Placed> = emptyList()
    private var view: Any? = null

    /** [view]: what is filtered and searched; asked for by the owner, so another one is shown at once. Doesn't remember: [shown] does. */
    fun of(fresh: List<Placed>, view: Any?, held: Boolean, loaded: (String) -> ChatRow? = { null }): List<Placed> = if (held && view == this.view) hold(last, fresh, loaded) else fresh
    fun shown(list: List<Placed>, view: Any?) { last = list; this.view = view }
}

/**
 * [last]'s order with what [fresh] knows: a chat that is gone goes, one from further down than all of them comes after them; another new
 * one waits. One that is only not reached any more, as newer ones came, isn't gone: it is still [loaded].
 */
internal fun hold(last: List<Placed>, fresh: List<Placed>, loaded: (String) -> ChatRow? = { null }): List<Placed> {
    val now = fresh.associateBy { it.key }
    val had = last.mapTo(HashSet()) { it.key }
    val kept = last.mapNotNull { p -> (now[p.key]?.row ?: loaded(p.key))?.let { p.copy(row = it) } }
    return kept + fresh.takeLastWhile { it.key !in had }.filter { kept.isEmpty() || it.section >= kept.last().section }
}

/** What stands above the rows and would push them: while they are held ([NowOrder]), it stays as it was too. */
internal class Steady<T>(private var last: T) { fun of(now: T, held: Boolean): T { if (!held) last = now; return last } }

/** More rows than this in NOW fold behind "Show 3 more". */
internal const val NOW_ROWS = 6

/** The second line of a row about a task: what happened ([state]), and the most useful thing known about it. [fetching]: the phone is busy with it now, not the agent. */
data class RowLine(val kind: Kind, val state: String, val detail: String? = null, val fetching: Boolean = false) { enum class Kind { Asks, Failed, Missed, Stopped, Finished, Works } }

internal fun rowLine(d: Doing, agentName: String): RowLine? {
    val s = d.run
    return when {
        s == null -> d.ending?.let { e ->
            when (e.how) {
                Ending.How.Finished -> if (e.missed) RowLine(RowLine.Kind.Missed, missedWords(e.approvals, e.questions), e.line) else RowLine(RowLine.Kind.Finished, "Finished", e.line)
                Ending.How.Failed -> RowLine(RowLine.Kind.Failed, "Couldn't finish", e.line)
                Ending.How.Stopped -> RowLine(RowLine.Kind.Stopped, "Stopped")
            }
        }
        d.lost -> RowLine(RowLine.Kind.Failed, "Couldn't finish", "$agentName restarted mid-task")
        // Out of reach it may have been answered already: only what was last seen is said, not what it was about.
        s.outcome == null && waitsForOwner(s) && !asksOwner(s) -> RowLine(RowLine.Kind.Asks, rowWords(s, ""))
        s.outcome == null && asksOwner(s) -> s.prompts.firstOrNull { it.kind == if (s.phase == RunPhase.WaitingApproval) Prompt.Kind.Approval else Prompt.Kind.Clarify }.let { p ->
            RowLine(RowLine.Kind.Asks, askWords(s), p?.let { if (it.kind == Prompt.Kind.Approval) it.description.ifBlank { it.command } else it.question }?.let(::oneLine))
        }
        s.conn == Conn.Reconnecting && s.outcome == null -> RowLine(RowLine.Kind.Works, "Reconnecting…", fetching = true)
        else -> RowLine(RowLine.Kind.Works, "Working", step(s), fetching = s.outcome != null)
    }
}

/** #145: what ran out while the owner was away. */
private fun missedWords(approvals: Int, questions: Int): String = when {
    questions == 0 -> if (approvals == 1) "You missed an approval" else "You missed $approvals approvals"
    approvals == 0 -> if (questions == 1) "You missed a question" else "You missed $questions questions"
    else -> "You missed ${approvals + questions} requests"
}

/** What it is doing, else the last thing it did. */
private fun step(s: RunUi): String = when {
    s.outcome != null -> "Getting the reply…"
    else -> liveLineText(s).takeIf { it != "Thinking…" }
        ?: (s.log.lastOrNull { it is app.talaria.run.LogItem.Tool } as? app.talaria.run.LogItem.Tool)?.let { "${it.verb} ${it.label}" } ?: "Thinking…"
}.let { oneLine(it) ?: "Thinking…" }

private fun oneLine(s: String): String? = app.talaria.links.WebAddress.plain(s, 160).ifBlank { null }
