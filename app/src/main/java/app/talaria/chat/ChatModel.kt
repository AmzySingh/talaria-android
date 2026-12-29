package app.talaria.chat

import app.talaria.history.Missed
import app.talaria.history.MissedApprovals
import app.talaria.history.ReplyQuote
import app.talaria.history.StepOutput
import app.talaria.history.AddedRows
import app.talaria.history.AddedWords
import app.talaria.history.AnswerCards
import app.talaria.history.CardedReply
import app.talaria.history.Transcript
import app.talaria.history.Turn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.MessageDto
import app.talaria.api.Prompt
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.attach.Attached
import app.talaria.attach.Parts
import app.talaria.attach.tooMuch
import app.talaria.data.Drafts
import app.talaria.data.Waiting
import app.talaria.data.KeptReply
import app.talaria.data.SavedAnswer
import app.talaria.data.chatKey
import app.talaria.run.AnswerCheck
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import app.talaria.run.ModelChoice
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.Why
import app.talaria.run.clean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** What the reply footer says (§7.5): the model actually used, tokens, cost. */
data class Footer(val model: String?, val fallback: Boolean, val tokens: Long?, val cost: Double?, /** Another model answered than this one, which was asked. */ val answeredInstead: String? = null)

/** Facts about a finished run kept after its live overlay is merged into history. */
data class TurnMeta(
    val footer: Footer? = null, val error: RunError? = null, val stopped: Boolean = false, val workedMs: Long? = null,
    /** The live work log, kept when the transcript has no tool rows to rebuild it from. */
    val liveLog: List<app.talaria.run.LogItem> = emptyList(),
    /** #223: [liveLog] is the whole task's, and turns before this one show their part of it (what was added cuts a task into several). */
    val part: Boolean = false,
    /** The provider it went out with (null: the agent's own): a limit that is said is this one's, whatever has been picked since. */
    val provider: String? = null,
    /** DEC-8: the agent restarted under it, and it never finished: how many steps had. */
    val restartedAfter: Int? = null,
    /** #221: for a history whose rows say no time. */
    val sentAtMs: Long? = null, val repliedAtMs: Long? = null,
)

/** WRITE-2: where a message goes while a task runs: into it ("Add now"), after it ("When it's done"), or after it only if it succeeds. */
enum class ComposeMode { Steer, Queue, IfOk }

/** WRITE-2: what Send does now, as the chips, the clock on it and the large box's title say it. */
enum class Goes(val words: String?) { Message(null), Now(null), Done("When it's done"), IfOk("If it succeeds"), Waiting("Add to what's waiting") }

/**
 * State holder for one chat screen (§5.3, §6, §7). History comes from `/messages` (cache first),
 * live runs from [app.talaria.run.RunRegistry]; when a run ends its transcript is merged in one step.
 */
class ChatModel(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val toaster: Messages,
    agentId: String,
    session: SessionDto?,
    /** A new chat opened with text in the box ("Ask {agent} instead"): drafted apart from an ordinary new chat. */
    private val prefilled: Boolean = false,
    /** How an agent's errors are worded and said. */
    private val errors: ErrorWords = graph.apiErrorWords,
    /** The model it went to before the phone closed the app, and whether the owner had picked that in it ([picked]). */
    chosen: ModelChoice? = null, chosenPicked: Boolean = true,
    /** The agent hadn't answered a pick by then. Whether it took it only its record says: until that is in, the chat's model isn't known, as with one opened by its id. */
    unanswered: Boolean = false,
) {
    /** So it is on a screen where a message, or words that are queued, ask the agent for the chat's model themselves: the row it was opened from can be older. */
    private var unanswered = unanswered
    /** The history as loaded from the agent, and its paging. */
    private val pages = ChatHistory()
    private val merging = mutableSetOf<String>()
    /** True once live server history (not only cached rows) has been applied to this screen. */
    private var serverSynced = false

    var agentId by mutableStateOf(agentId)
        private set
    var session by mutableStateOf(session)
        private set
    val sessionId: String? get() = session?.id

    var choice by mutableStateOf(ModelChoice(null, null, null))
        private set
    /** False: opened by its id alone, so [choice] is only the agent's last-used one, until the agent's record of the chat is in. */
    var choiceKnown by mutableStateOf(session == null || !unanswered && (chosen != null || session.model != null))
        private set

    val history: List<MessageDto> get() = pages.history
    /** See [ChatHistory.compactedOffered]. */
    val compactedOffered: Boolean get() = pages.compactedOffered
    val hasOlder: Boolean get() = pages.hasOlder
    var loadingOlder by mutableStateOf(false)
        private set
    var loadingFirst by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    /** The app's returns to the front, as last looked at by this chat (it refreshes on one it hasn't). */
    var lookedAtReturns = graph.returns.value

    /** Local ids of runs started or followed from this screen. */
    private val myRuns = mutableStateListOf<String>()
    /**
     * The tasks this screen shows, held until their reply is in [history]. The app may let go of a finished task at any
     * moment (another screen closing, the chat not marked as shown): what the owner is reading must not go with it.
     */
    private val held = mutableStateMapOf<String, RunTracker>()
    val merged = mutableStateMapOf<String, Boolean>()
    /** Finished runs whose question never showed up in history: their overlay stays as the turn. */
    val liveKept = mutableStateMapOf<String, Boolean>()
    /** DEC-4: of those, whether the agent has the question all the same ([hasQuestion]). Missing: not known. */
    val agentHas = mutableStateMapOf<String, Boolean>()
    val meta = mutableStateMapOf<String, TurnMeta>()
    /** By turn, the task whose live row it took the place of on this screen: its reply stays where that stood. */
    val tookOver = HashMap<String, String>()
    /** #102: the details of replies this phone saw end, by turn; kept in the cache so they outlive the screen. */
    val details = mutableStateMapOf<String, ReplyDetails>()
    val logOpen = mutableStateMapOf<String, Boolean>()
    val stepOpen = mutableStateMapOf<String, Boolean>()
    /** A step opens in its own turn only (or in its task, while that is live): some models count their steps from 0 again in every answer. */
    fun stepIsOpen(turn: String, step: String) = stepOpen["$turn/$step"] == true
    fun toggleStep(turn: String, step: String) { stepOpen["$turn/$step"] = !stepIsOpen(turn, step) }
    /** 1.10.0: a turn's log lists only its failed steps, by the same keys as [logOpen]. */
    val failedOnly = mutableStateMapOf<String, Boolean>()
    /** 1.10.0: wrapped code blocks, "turn key#place", by the same keys as [logOpen] ([app.talaria.markdown.CodeWraps]). */
    val wrapped = mutableStateMapOf<String, Boolean>()

    /** Where this chat's unsent typing is kept. */
    private val draftKey: String get() = sessionId?.let { chatKey(agentId, it) } ?: Drafts.newChat(agentId, prefilled)
    /** The ordinary message box. Own-words answers are kept apart ([answerText]) and never end up here by themselves. */
    var draft: String
        get() = graph.drafts[draftKey].text
        set(v) { if (v.isBlank()) later = null; graph.drafts.setText(draftKey, v) }
    /** What is attached to the ordinary message, not sent yet. */
    val files: List<Attached> get() = graph.drafts[draftKey].files
    val attaching: Int get() = graph.importer.busy(draftKey)
    /** What was picked with +. It can come back after a Send that was tapped as the picker opened: then it is to be picked again. */
    fun attach(uris: List<android.net.Uri>) { onItsWay()?.let { toaster.show("$it Then pick it again.") } ?: graph.importer.add(draftKey, uris) }
    /** The camera's photo is nowhere else, so it is never refused: a message on its way out of the box has changed then, and waits for another Send. */
    fun attachPhoto(f: java.io.File) = graph.importer.addPhoto(draftKey, f)
    /** WRITE-13: into the message, never an answer. [letGo]: see [app.talaria.attach.Importer.addPasted]. */
    fun attachPasted(uris: List<android.net.Uri>, letGo: () -> Unit) = graph.importer.addPasted(draftKey, uris, letGo)
    /** WRITE-13: why the box takes no picture at this moment; empty: it is locked. Null: it does. Asked as it is pasted, the box may not be drawn anew yet. */
    fun noPicture(): String? = when { graph.locked.value -> ""; answering != null -> "A picture can't go with an answer."; else -> onItsWay() }
    /** Why nothing can be attached at this moment, by whatever way: a message is on its way out of the box. Null: it can. */
    fun onItsWay(): String? = if (holding != null || placing) Drafts.WAIT else graph.drafts.whyNot(draftKey)
    /** 1.12.1 (KEEP-6): a photo kept in Saved, by its note's id. */
    fun attachKept(id: String) = graph.importer.addKept(draftKey) { graph.collected.photoBytes(id) }
    fun detach(a: Attached) = graph.importer.remove(draftKey, a)
    /** 0.0.10: a PDF with all its pages. */
    fun detach(all: List<Attached>) = graph.importer.remove(draftKey, all)
    fun stopAttaching() = graph.importer.cancel(draftKey)
    /** 1.12.4 (#214): a PDF that went in as words, its pages as pictures instead. */
    fun canBePictures(a: Attached) = graph.importer.canBePictures(a)
    fun asPictures(a: Attached) = graph.importer.asPictures(draftKey, a)
    fun picture(a: Attached): ByteArray? = graph.attached.get(a)
    /**
     * WRITE-2: "later", chosen for the words in the box and for the task that ran then. Both have to be the same still: with another task,
     * or none, it counts for nothing, and it goes once the words have gone or are taken out. Never saved.
     */
    class Later internal constructor(internal val task: RunTracker, internal val ifOk: Boolean)
    private var later by mutableStateOf<Later?>(null)
    /** Counts the owner's own choices: what Send does has changed by itself when this hasn't. */
    var choices by mutableStateOf(0)
        private set
    var mode: ComposeMode
        get() = later?.takeIf { it.task === atWork() }.let { if (it == null) ComposeMode.Steer else if (it.ifOk) ComposeMode.IfOk else ComposeMode.Queue }
        set(m) {
            choices++; later = if (m == ComposeMode.Steer) null else atWork()?.let { Later(it, m == ComposeMode.IfOk) }
            if (sending != null) sending = kept(planFor(atWork(), later)) // tapped while it waits for Undo: that is what happens
        }
    /** A choice tapped as [plan] was drawn: for that task, or for none. */
    fun choose(m: ComposeMode, plan: Plan) { if (plan.task === atWork()) mode = m }
    private fun atWork(): RunTracker? = activeRun(graph.runs.trackers.value)?.takeIf { it.state.value.error !is RunError.Compressing }

    /**
     * What a tap on Send does with a message, decided here and nowhere else: the choices, the clock on Send, the large box's title and the
     * send itself go by the same one. It is for [task] (null: none runs): words never go into another one than they were shown to go into.
     * [ifOk]: only if that succeeds; with something waiting already they go as one message, by the first one's rule.
     */
    data class Plan(val goes: Goes, val task: RunTracker? = null, val ifOk: Boolean = false, val made: Later? = null)
    fun plan(): Plan = sending?.let(::asItStands) ?: planFor(atWork(), later)
    /** #57: what waits for Undo was sent to do this. Only the owner changes it, by a tap in the row. */
    private var sending by mutableStateOf<Plan?>(null)
    /** "Later" stays that once it is sent, also if it was only so because the task couldn't take anything in yet. */
    private fun kept(p: Plan) = if (p.task == null || p.made != null || p.goes == Goes.Now || p.goes == Goes.Message) p else p.copy(made = Later(p.task, p.ifOk))
    /** What [p] comes to with the task as it is now: after another one that runs by then, never into it. */
    private fun asItStands(p: Plan): Plan {
        val t = atWork() ?: return p
        return if (t === p.task) planFor(t, p.made) else if (p.ifOk && p.task?.state?.value?.clean == false) p else planFor(t, Later(t, false))
    }
    private fun planFor(t: RunTracker?, chosen: Later?): Plan {
        val s = t?.state?.value
        val c = chosen?.takeIf { it.task === t }
        // One a restart stopped is closed first, and the words go then (DEC-8); it didn't succeed, so what was to wait for that still says so and is kept back.
        if (s == null || s.outcome != null || s.lost && c?.ifOk != true) return Plan(Goes.Message, t)
        return when {
            c == null && canAdd(s) -> Plan(Goes.Now, t)
            s.queued != null -> Plan(Goes.Waiting, t, s.queuedIfOk, c)
            c?.ifOk == true -> Plan(Goes.IfOk, t, true, c)
            else -> Plan(Goes.Done, t, false, c)
        }
    }
    /** Not accepted yet (no run id), a task can't take anything in; nor one that is being stopped. */
    fun canAdd(s: app.talaria.run.RunUi): Boolean = s.runId != null && !s.stopping
    /** DEC-10: what the working task waits for: the question the box can answer, and whether an approval comes before it. */
    private var question by mutableStateOf<Prompt?>(null)
    private var approvalFirst by mutableStateOf(false)
    /** Stop was tapped: nothing has to be answered first any more, though the card is there until the task ends. */
    private var stopped by mutableStateOf(false)
    /**
     * The question the owner gave the box to, by a tap on its card or by typing its answer, and the draft as it was then:
     * words put into the draft since take the box back, unless an answer is begun.
     */
    private var boxFor by mutableStateOf<Pair<Prompt, String>?>(null)
    /** The box has the cursor: an answer begun earlier doesn't come up under it. */
    var boxInUse = false
        set(on) { field = on; typedIn = on; lookAtPrompts() }
    /** 0.0.9: the same, for what is drawn by it. */
    var typedIn by mutableStateOf(false)
        private set
    /**
     * DEC-10: the box holds the answer to this question instead of the draft. By itself only while the box is empty, and an answer
     * begun earlier only while nobody writes in it either; else once the owner taps the card. Then it keeps the box, also under an approval.
     */
    val answering: Prompt? get() {
        val q = question ?: boxFor?.first ?: return null
        val given = boxFor?.let { (p, was) -> same(p, q) && (was == draft || begun(q)) } == true
        return q.takeIf { given || !stopped && !approvalFirst && !begun(q) && boxEmpty }
    }
    private val boxEmpty: Boolean get() = draft.isBlank() && files.isEmpty() && attaching == 0
    /** An answer is written, or on its way. */
    private fun begun(p: Prompt) = graph.drafts[draftKey].answers.any { it.isFor(p) && it.text.isNotBlank() }
    /** DEC-10: the task waits for an answer that isn't what the box holds: nothing goes out of it meanwhile. */
    val answerFirst: Boolean get() = !stopped && (approvalFirst || question != null && answering == null)
    /** Counts the owner's own sends, so the screen knows when to jump to the bottom. */
    var sends by mutableStateOf(0)
        private set
    /** The sends the screen has already jumped for: coming back to it from another screen isn't a new one. */
    var sendsShown = 0
    /** The chat's own totals from the agent: the only model/token facts Hermes keeps about older replies. */
    var chatInfo by mutableStateOf(session)
        private set
    /** [chatInfo] is the agent's own record, not what the chat was opened with: naming no model, it says that there is none. */
    private var recordIn = false
    /** The last refresh failed and what's shown came from the phone. */
    var showingSaved by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    /** `pending_steer` text that never reached the agent (§6.4). */
    var undelivered by mutableStateOf<String?>(null)
    /** #108: a follow-up queued "If it succeeds" whose task didn't: kept here, unsent, for the owner. */
    var heldBack by mutableStateOf<String?>(null)

    val agent: AgentConfig? get() = graph.agents.value.firstOrNull { it.id == agentId }
    /** The first message is being saved. */
    private var moving by mutableStateOf(false)
    /** A send is being placed: what the chat holds is about to change hands. */
    val placing: Boolean get() = moving
    /** Sent while the message before it was still being saved ([moving]), so with no task to go after yet: sent once there is one. One at most; its words stay where they are until then. */
    private var behind: (() -> Unit)? = null
    private var behindFrom: From? = null
    val isNew: Boolean get() = session == null && myRuns.isEmpty() && !moving

    // ------------------------------------------------------------ opening

    /** READ-1: the chat was opened on a reply not read yet, and its reader hasn't moved: it stays at that reply's start ([app.talaria.ui.chat.LandOnReply]). */
    var landing by mutableStateOf(false)
    /** That reply's words, once the agent's own rows are in: one that comes after it is not gone to. */
    var landedOn: String? = null
    private var awaits = false // back in the app: that reply may come only with the messages asked for next
    fun land(back: Boolean = false) { landedOn = null; awaits = back; landing = true }
    @Volatile private var moved = false
    /** The reader went somewhere themselves (a scroll, a jump, a message sent, something opened): a landing is over, and the one for opening the chat, if it is still to come, isn't done. */
    fun readerMoved() { moved = true; landing = false; moves++ }
    /** How often: some of those moves are over at once, and nothing else tells of them. */
    var moves = 0; private set
    fun awaited() { if (awaits) { awaits = false; landedOn = null } }

    private fun open(s: SessionDto) {
        val key = chatKey(agentId, s.id)
        graph.runs.show(this, key)
        // The app's scope: opened and straight back is read too.
        val justEnded = key in graph.runs.justEnded.value // the list shows it as unread before storage has it
        graph.scope.launch { if (runCatching { graph.store.takeUnread(key) }.getOrDefault(false) || justEnded) { if (!moved) land() } } // a full phone can't save it: no crash for a mark
        readUndelivered()
        app.talaria.notify.Notifier.cancel(graph.context, agentId, s.id)
        graph.runs.forChat(agentId, s.id).forEach { take(it) }
        readSaved(s.id)
        refreshLatest()
    }

    /**
     * The saved copy has been read (or there is none to read). Until then a kept reply isn't shown: it could stand in front of
     * the fuller reply the saved copy holds.
     */
    var savedRead by mutableStateOf(session == null)
        private set

    /** What the phone saved of the chat, read off the main thread while the agent is asked. */
    private fun readSaved(sid: String) {
        val a = agentId
        // Another screen of this chat is up (a notification opened over it): this one starts from its rows, not from an
        // empty moment while the disk is read. They are newer than the saved copy, which then isn't used.
        val other = graph.runs.shownBy(chatKey(a, sid)).firstNotNullOfOrNull { o -> (o as? ChatModel)?.takeIf { it !== this && it.savedRead } }
        val copied = other != null && other.history.isNotEmpty()
        if (other != null) { if (copied) { pages.fromCache(other.history); if (other.serverSynced) serverSynced = true }; other.details.forEach { (k, d) -> details.putIfAbsent(k, d) }; savedRead = true }
        scope.launch {
            val (rows, kept) = kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.messages(a, sid) to graph.cache.details(a, sid) }
            graph.sent.ready()
            savedRead = true
            if (agent == null || agentId != a || sessionId != sid) return@launch // another chat by now, or its agent gone
            // Only before the agent's own rows are in: those are newer than anything saved. A failed ask then shows what was saved.
            if ((copied || rows != null && pages.fromCache(rows)) && history.isNotEmpty() && loadError != null) { loadError = null; showingSaved = true }
            kept.forEach { (k, d) -> if (k !in details) details[k] = d }
            picturesHere()
        }
    }

    /** 0.0.9: the pictures the messages loaded name are this chat's too, also in a copy of the chat they were sent in: they stay as long as it does. */
    private fun picturesHere() {
        val sid = sessionId ?: return
        if (goneThere || graph.sent.known.isEmpty()) return
        graph.sent.seen(agentId, sid, history.filter { it.role == "user" }.flatMap { Parts.read(it.text, it.imageCount).hashes })
    }
    /** The agent has no such chat any more. */
    private var goneThere = false

    /** The last read got no answer from the agent; [cameBack]: how often it had come back when that began. */
    private var unread = false
    private var cameBack = 0
    /** #203: the agent can be reached again, and this chat couldn't be read before it came back: it is, once. */
    fun readAgain(came: Map<String, Int>) { if (unread && !refreshing && (came[agentId] ?: 0) > cameBack) refreshLatest() }

    fun refreshLatest() {
        val sid = sessionId ?: return
        val client = graph.client(agentId) ?: return
        if (refreshing) { lookAgain = true; return } // asked for during one: what came meanwhile may not be in it
        refreshing = true
        cameBack = graph.health.cameBack.value[agentId] ?: 0; unread = false
        loadingFirst = history.isEmpty()
        scope.launch {
            try {
                val look = titleLooks.begin()
                val asked = shared.times
                val info = try { client.getSession(sid) } catch (_: ApiException) { null } // before the rows: what comes after them isn't seen yet
                pages.pageLock.withLock {
                    val page = client.messages(sid, PAGE).data
                    graph.sent.ready()
                    applyLatest(page)
                    if (page.size >= PAGE) pages.hasOlder = true
                    pages.offerCompacted(client, sid) // all of the live rows in one page
                }
                loadError = null
                learnChoice(info, asked)
                info?.let { chatInfo = it; recordIn = true; learnTitle(it, look); graph.seen(agentId, sid, it.message_count) }
            } catch (e: ApiException) {
                unread = e.kind == ApiException.Kind.Network
                if (e.noSuchChat) { // deleted elsewhere: its pictures go here too, also those sent before Hermes shortened it (only the saved list names its first part)
                    goneThere = true
                    val a = agentId
                    val first = kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.sessions(a) }?.firstOrNull { it.id == sid }?.lineageRootId
                    graph.sent.forgetChats(a, listOfNotNull(sid, first))
                }
                if (history.isEmpty()) loadError = agent?.let { errors.text(it, e) } else showingSaved = true
            } finally {
                loadingFirst = false
                refreshing = false
                if (lookAgain) { lookAgain = false; refreshLatest() }
            }
        }
    }
    private var lookAgain = false

    /** Call with [ChatHistory.pageLock] held. */
    private fun applyLatest(page: List<MessageDto>, limit: Int = PAGE) {
        pages.applyLatest(page, limit)
        serverSynced = true
        showingSaved = false
        sessionId?.let { sid -> val a = agentId; val rows = history; graph.scope.launch(graph.cacheIo) { graph.cache.putMessages(a, sid, rows) } }
        goneThere = false; picturesHere()
        settleKept(); settleAdded()
        olderThanTasks = false
        findAgain()
    }

    /** More of the history is here: the tasks that ended without it are looked for again, further back if need be. Until then a failed one's card has no button (DEC-4). */
    private fun findAgain() {
        if (liveKept.isEmpty() || olderThanTasks) return
        val left = trackers(graph.runs.trackers.value).filter { liveKept[it.localId] == true && findTurn(it.state.value) == null }
        // Once it is known to have the question, a history with a page missing doesn't take that back: "Send again" would do the finished steps twice.
        for (t in left) hasQuestion(t.state.value)?.let { if (agentHas[t.localId] != true) agentHas[t.localId] = it }
        onRunStates()
        if (left.any(::hasNoButton)) loadOlder(userAsked = true)
    }
    /** [history] is from before a task that is over ([liveKept]): that its question isn't in it says nothing. */
    private var olderThanTasks = false
    private fun hasNoButton(t: RunTracker) = liveKept[t.localId] == true && agentHas[t.localId] == null && t.state.value.let { it.error != null && it.finishedSteps > 0 }

    /** A page failed to load: stop paging automatically until the user taps retry or the chat reloads. */
    var olderFailed by mutableStateOf(false)

    fun loadOlder(userAsked: Boolean = false) {
        if (loadingOlder || !hasOlder || sessionId == null || (olderFailed && !userAsked)) return
        loadingOlder = true
        scope.launch {
            try { olderFailed = !loadOlderNow(TRANSCRIPT_WINDOW) } finally { loadingOlder = false }
            if (!olderFailed) { picturesHere(); findAgain() }
        }
    }

    // ------------------------------------------------------------ runs

    fun trackers(all: List<RunTracker>): List<RunTracker> =
        (all.filter { it.localId in myRuns } + held.values.filter { h -> h.localId in myRuns && all.none { it.localId == h.localId } }).sortedBy { it.state.value.startedAtMs }

    /**
     * #64: the steps each working task had on screen when this chat was last left (the app going off screen), so coming
     * back can say how many came since. What was on screen, not what the stream did: reconnects and their order don't
     * change it. Not saved: after the app is killed, nothing is said.
     */
    val lookedSteps = mutableStateMapOf<String, Int>()
    /** The last step count and words of a task this screen let go of (finished and merged) while a look-away was kept for it. */
    private val doneSteps = mutableStateMapOf<String, Pair<Int, String>>()
    /** Behind the app lock nothing has been seen since the last time: what was recorded then stays. */
    fun leftScreen(live: List<RunUi>, locked: Boolean) { if (!locked) live.filter { it.outcome == null }.forEach { lookedSteps[it.localId] = it.toolCount } }
    /** The task's steps now, from its tracker or, once let go, its last count; null when neither is known. */
    fun stepsNow(localId: String, all: List<RunTracker>): Int? = all.firstOrNull { it.localId == localId }?.state?.value?.toolCount ?: doneSteps[localId]?.first
    /** The words of a task this screen has let go of, to name it where it's no longer the task shown. */
    fun doneText(localId: String): String? = doneSteps[localId]?.second
    /** Steps on screen now that weren't when the chat was left; 0 when it wasn't left with this task working. */
    fun newSince(localId: String, all: List<RunTracker>): Int = lookedSteps[localId]?.let { b -> stepsNow(localId, all)?.let { (it - b).coerceAtLeast(0) } } ?: 0
    fun seenSince(localId: String) { lookedSteps.remove(localId); doneSteps.remove(localId) }
    /** A sheet or dialog covers the chat: nothing under it is seen. Set by the screen. */
    var covered by mutableStateOf(false)
    /** 0.0.9: nothing is asked, looked for or open that needs the whole width: with little height the chat may stand beside the box. Set by the screen. */
    var mayStandBeside by mutableStateOf(false)
    private var ticks: Pair<Pair<String, Int?>, androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean>>? = null
    /** What is ticked on a question with several answers, kept while an approval takes its card's place. Of one question at a time. */
    fun ticksFor(p: app.talaria.api.Prompt): androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean> {
        ticks?.let { (of, t) -> if (of == p.id to p.generation) return t }
        return androidx.compose.runtime.mutableStateMapOf<String, Boolean>().also { ticks = (p.id to p.generation) to it }
    }
    /** #191: what was tapped on each prompt that still waits, and whether it may not have arrived (the cards' own state, kept while another screen covers them). */
    private val answers = HashMap<Any, app.talaria.ui.chat.Answering>()
    /** For an answer on its way: it outlives this screen. */
    val appScope: CoroutineScope get() = graph.scope
    /** [sent]: an answer that was on its way already when this screen came: its button's name, and what comes of it. */
    fun answerTo(prompt: Any, sent: () -> Pair<String, kotlinx.coroutines.Deferred<RunTracker.Result>>?) = answers.getOrPut(prompt) {
        val s = sent() ?: return@getOrPut app.talaria.ui.chat.Answering()
        app.talaria.ui.chat.Answering(s.first).also { a -> graph.scope.launch { a.done(s.second.await() != RunTracker.Result.Failed) } }
    }
    fun answersOnlyFor(prompts: List<Any>) { answers.keys.retainAll(prompts.toSet()) }
    /** #117: the approval (its id and generation) pulled up into the decision desk; only a view, never an answer. */
    var desk by mutableStateOf<Pair<String, Int?>?>(null)
    /**
     * #153: the approval (its id and generation) Hermes confirmed denied here: follow-up suggestions are offered for it until one
     * is used, they are dismissed, something is sent or another prompt comes. On this screen only (not saved): only a view.
     */
    var deniedFollowUp by mutableStateOf<Pair<String, Int?>?>(null)
    /** #153: a suggestion goes in the box after anything already there (never over it), for the owner to check. Sends nothing. */
    fun useFollowUp(text: String) { graph.drafts.update(draftKey) { it.copy(text = Drafts.joined(it.text, text)) }; deniedFollowUp = null }

    /** The tasks shown as live turns (running, or over and not yet in [history]), oldest first. */
    fun liveRuns(all: List<RunTracker>, stateOf: (RunTracker) -> RunUi = { it.state.value }): List<Pair<RunTracker, RunUi>> =
        trackers(all).map { it to stateOf(it) }.filter { merged[it.first.localId] != true || it.second.transcript == null || liveKept[it.first.localId] == true }.map { (t, s) -> t to stillUnread(s) }

    /** #223: a finished task's card says "Not read yet" only while the chat's own list does: that one is looked at again, the card's copy isn't. */
    private fun stillUnread(s: RunUi): RunUi {
        if (s.outcome == null || s.added.none { it.state == AddedWords.State.Waiting }) return s
        val waits = addedHere.filter { it.task == s.localId && it.state == AddedWords.State.Waiting }.mapTo(HashSet()) { it.id }
        return s.copy(added = s.added.filter { it.state != AddedWords.State.Waiting || it.id in waits })
    }

    /** #181: superseded duplicate user row keys from automatic compression retries in this chat. */
    val hiddenRows: Set<String> get() = sessionId?.let { graph.deferredRows.of(chatKey(agentId, it)) }.orEmpty()
    private val visibleHistory: List<MessageDto> get() = hiddenRows.let { hide -> if (hide.isEmpty()) history else history.filterNot { it.key in hide } }

    private fun turnsNow(): List<Turn> = AddedRows.marked(Transcript.turns(visibleHistory), addedHere)

    /** The history turns shown above them. */
    fun shownTurns(live: List<Pair<RunTracker, RunUi>>): List<Turn> =
        KeptPlacement.withKept(AddedRows.notTwice(AddedRows.marked(Transcript.turns(liveOverlayKeyCut(live.map { it.second })), addedHere), live.map { it.second }), if (savedRead) kept else emptyMap(), live.mapTo(HashSet()) { it.first.localId }, hasOlder, ::questionsSince)

    /** This screen shows [t] from now on, and sees it through to its merge even if the app lets go of it. */
    private fun take(t: RunTracker) {
        if (t.localId !in myRuns) myRuns += t.localId
        if (held.put(t.localId, t) != null) return
        choiceFrom(t); limitAsSent(t)
        if (t.asksModel && !choiceKnown && t.localId !in shared.older) asking += t.localId
        scope.launch { t.state.first { it.synced }; onRunStates() }
    }

    /** Once it is known what [t] goes out with. */
    private fun limitAsSent(t: RunTracker) { if (!t.asksModel && t.localId !in limitBefore) limitBefore[t.localId] = limitOf(t.state.value)?.raw }

    private fun letGo(t: RunTracker) {
        if (t.localId in lookedSteps) t.state.value.let { doneSteps[t.localId] = it.toolCount to it.userText } // #64: finished while away still says so
        myRuns.remove(t.localId); held.remove(t.localId); liveKept.remove(t.localId); agentHas.remove(t.localId)
        graph.runs.release(t)
    }

    // ------------------------------------------------------------ replies the agent's history doesn't hold

    /** By task. Shown in its turn, or as a turn of its own, until the agent's history has the reply. */
    val kept: Map<String, KeptReply> get() = sessionId?.let { graph.keptReplies.of(chatKey(agentId, it)) }.orEmpty()

    private fun keep(task: String, reply: KeptReply?) { if (reply != kept[task]) sessionId?.let { graph.keptReplies.set(chatKey(agentId, it), task, reply) } }

    /** What other tasks asked in this chat from [atMs] on, except [except] (see [KeptPlacement]). */
    private fun questionsSince(atMs: Long, except: String): Set<String> = graph.runs.questionsSince(agentId, sessionId, atMs, except)

    private fun settleKept() {
        val all = kept // as it is now: one that is settled still marks where another ends
        if (all.isEmpty()) return
        val turns = turnsNow()
        val live = trackers(graph.runs.trackers.value).mapTo(HashSet()) { it.localId } // those settle when they are merged
        KeptPlacement.settle(all, turns, live, hasOlder, ::questionsSince).forEach { (task, reply) -> settle(all, task, reply) }
    }
    /** Another screen of this chat may not have the rows this one has just read: a copy it shows, one of [all], stays as it is until it does. */
    private fun settle(all: Map<String, KeptReply>, task: String, reply: KeptReply?) { if (task !in all || otherScreens().none { it.wouldLose(all, task, reply) }) keep(task, reply) }
    private fun otherScreens() = sessionId?.let { graph.runs.shownBy(chatKey(agentId, it)) }.orEmpty().filterIsInstance<ChatModel>().filter { it !== this }

    /** With [reply] kept for [task] instead (null: none), this screen, by the rows it has, would no longer show what could be read. */
    private fun wouldLose(all: Map<String, KeptReply>, task: String, reply: KeptReply?): Boolean {
        if (trackers(graph.runs.trackers.value).any { it.localId == task }) return false // shown live here
        val turns = turnsNow()
        return if (reply != null) reply.turn != null && hasOlder && turns.none { it.key == reply.turn }
        else KeptPlacement.settle(all, turns, emptySet(), hasOlder, ::questionsSince).none { (t, r) -> t == task && r == null }
    }

    private fun onRunStates() {
        // The box answers a question until that is settled anywhere; the typed text stays apart.
        boxFor?.let { (p, _) -> if (trackerAsking(p) == null) boxFor = null }
        // A kept overlay (its question wasn't in history) goes once history catches up, so it isn't shown twice.
        for (t in trackers(graph.runs.trackers.value).filter { liveKept[it.localId] == true }) {
            if (findTurn(t.state.value) != null) finishMerge(t, t.state.value)
        }
        // Runs started elsewhere for this chat (a queued "send after" message, a restored run) show here too.
        sessionId?.let { sid -> graph.runs.forChat(agentId, sid).forEach { if (merged[it.localId] != true) take(it) } }
        lookAtPrompts()
        for (t in trackers(graph.runs.trackers.value)) {
            val s = t.state.value
            if (session == null && s.sessionId != null && s.agentId == agentId) adoptSession(s.sessionId, t.choice)
            if (!choiceKnown && t.toldModel && t.localId !in shared.older) choiceFrom(t, learned = true) // #204: the agent has told the task the chat's own model
            if (t.toldModel && asking.remove(t.localId)) wentWith(t.choice)
            limitAsSent(t)
            if (s.synced && merged[t.localId] != true) mergeRun(t, s)
            // Once, when it failed for a reason a limit may explain: the reset time is only there.
            val why = (s.error as? RunError.Failed)?.why
            if ((why == Why.Limit || why == Why.Down || why == Why.Throttled) && looks.put("end-" + t.localId, 1) == null) scope.launch { graph.models.look(agentId) }
        }
    }

    private fun noChatYet(t: RunTracker) = t.state.value.let { it.agentId == agentId && it.sessionId == null && it.sendFailed }

    /** Told when a new chat gets its id, so that coming back to this screen comes back to this chat. */
    var onAdopted: (agentId: String, session: SessionDto) -> Unit = { _, _ -> }
    /** Told when the agent took a model picked here. */
    var onModel: (agentId: String, sessionId: String, model: String) -> Unit = { _, _, _ -> }

    /** [sent]: what its first message went with, and the agent has the chat on. */
    private fun adoptSession(id: String, sent: ModelChoice) {
        // Another message's chat now: one that still has none waits for the next new chat.
        trackers(graph.runs.trackers.value).filter { noChatYet(it) }.forEach { myRuns.remove(it.localId); held.remove(it.localId) }
        val typedMeanwhile = draftKey
        // Another model was picked since: that is a pick like any other, now that there is a chat to ask it for.
        val since = choice.takeIf { picked && it.model != null && !sendChoice().sameModel(ModelCatalog.sendable(graph.models.options.value[agentId], sent)) }
        if (since != null) choice = sent
        session = SessionDto(id = id, model = choice.model, title = null, last_active = graph.runs.now() / 1000.0)
        graph.runs.show(this, chatKey(agentId, id))
        graph.drafts.move(typedMeanwhile, draftKey)
        keepChoice()
        session?.let { onAdopted(agentId, it) }
        since?.model?.let { pickModel(it, since.provider, withLevel = since.effort != sent.effort, level = since.effort, fast = since.fast) }
    }

    // ------------------------------------------------------------ own-words answers

    private fun SavedAnswer.isFor(p: Prompt) = promptId == p.id && generation == p.generation
    private fun trackerAsking(p: Prompt): RunTracker? =
        trackers(graph.runs.trackers.value).lastOrNull { t -> t.state.value.prompts.any { it.id == p.id && it.generation == p.generation } }

    private fun same(a: Prompt, b: Prompt) = a.id == b.id && a.generation == b.generation
    private fun lookAtPrompts() {
        val s = activeRun(graph.runs.trackers.value)?.state?.value?.takeIf { !it.lost }
        val stop = s?.stopping == true
        if (stop && !stopped) boxFor = null // what is written next is about what to do now
        stopped = stop
        approvalFirst = s?.approval != null
        question = s?.question
        question?.let { q -> if (!stop && !boxInUse && boxEmpty && begun(q) && boxFor?.let { same(it.first, q) } != true) boxFor = q to draft }
    }
    /** The task that waits for the owner, as it is at this moment (what is drawn can be a frame behind). */
    private fun waitsFor(): RunTracker? = current()?.takeIf { t -> t.state.value.let { !it.lost && !it.stopping && it.prompts.isNotEmpty() } }
    private fun sayAnswerFirst(inBox: Boolean) = toaster.show("Answer ${agent?.name ?: "the agent"} first." + if (inBox) " Your words are kept." else "")

    /** DEC-10: the card was tapped: the box is for this question now. The draft waits. */
    fun answerInOwnWords(p: Prompt) { lookAtPrompts(); boxFor = p to draft }

    fun answerText(p: Prompt): String = graph.drafts[draftKey].answers.firstOrNull { it.isFor(p) && !it.sending }?.text.orEmpty()

    /** Typing for one question: a late keystroke after it closed still belongs to it, never to the draft. */
    fun setAnswer(p: Prompt, text: String) {
        if (answering?.let { same(it, p) } == true) boxFor = p to draft // emptied to be written again, it is still the answer
        keepAnswer(p, text)
    }
    private fun keepAnswer(p: Prompt, text: String) = graph.drafts.update(draftKey) { d ->
        val i = d.answers.indexOfFirst { it.isFor(p) && !it.sending }
        val typed = SavedAnswer(p.id, p.generation, text)
        d.copy(answers = when {
            i < 0 -> if (text.isEmpty()) d.answers else d.answers + typed
            text.isEmpty() -> d.answers - d.answers[i]
            else -> d.answers.toMutableList().also { it[i] = typed }
        })
    }

    /** Dictated words go to the end of the box they were meant for, for review. */
    fun addSpoken(target: Prompt?, said: String) {
        val (quote, old) = ReplyQuote.split(if (target != null) answerText(target) else draft) // #55: a quote stays framed at the start
        val kept = old.trimEnd(' ', '\t')
        val text = (if (old.isBlank()) said else if (kept.endsWith('\n')) kept + said else "$kept $said").let { if (quote != null) ReplyQuote.withQuote(it, quote) else it }
        if (target != null) setAnswer(target, text) else draft = text
    }

    /** Answers whose question has closed: kept until the owner reuses or discards them. */
    fun closedAnswers(pending: List<Prompt>): List<SavedAnswer> =
        graph.drafts[draftKey].answers.filter { a -> !a.sending && a.text.isNotBlank() && pending.none { a.isFor(it) } }

    /** Puts it in the message box for review, after anything already there. Sends nothing. */
    fun useAsMessage(a: SavedAnswer) = graph.drafts.update(draftKey) { it.copy(text = Drafts.joined(it.text, a.text), answers = it.answers - a) }

    fun discardAnswer(a: SavedAnswer) = graph.drafts.update(draftKey) { it.copy(answers = it.answers - a) }

    /** Sends the typed answer to its question only. If that has closed, the text stays and nothing is sent. */
    fun sendAnswer(p: Prompt) {
        val body = answerText(p).trim()
        val a = agent ?: return
        if (body.isEmpty()) return
        val t = trackerAsking(p)
        if (t == null) { if (boxFor?.let { same(it.first, p) } == true) boxFor = null; return lookAtPrompts() }
        if (t.state.value.prompts.any { it.kind == Prompt.Kind.Approval }) return sayAnswerFirst(true)
        val key = draftKey
        // One at a time: the reply to the first decides what becomes of anything typed since.
        if (graph.drafts[key].answers.any { it.isFor(p) && it.sending }) return toaster.show("Still sending your last answer.")
        val posting = SavedAnswer(p.id, p.generation, body, sending = true)
        graph.drafts.update(key) { d -> d.copy(answers = d.answers.filterNot { it.isFor(p) && !it.sending } + posting) }
        sends++
        graph.scope.launch { // outlives this screen: the saved copy is only dropped once the agent has it
            val r = t.answer(p, body)
            val open = trackerAsking(p) != null
            graph.drafts.update(key) { d ->
                val newer = d.answers.firstOrNull { it.isFor(p) && !it.sending }
                val rest = d.answers.filterNot { it.isFor(p) }
                val text = if (r == RunTracker.Result.Ok) newer?.text.orEmpty() else Drafts.joined(body, newer?.text.orEmpty())
                d.copy(answers = if (text.isEmpty()) rest else rest + SavedAnswer(p.id, p.generation, text))
            }
            if (!open) { if (boxFor?.let { same(it.first, p) } == true) boxFor = null; lookAtPrompts() }
            when {
                r == RunTracker.Result.Ok -> Unit
                r == RunTracker.Result.Busy -> toaster.show("Still sending your last answer.")
                r == RunTracker.Result.Gone -> toaster.show("Question closed. Your answer is kept above.")
                open -> toaster.show("Not sent. Your answer is back in the box.")
                else -> toaster.show("Not confirmed. Your answer is kept above.")
            }
        }
    }

    private fun mergeRun(t: RunTracker, s: RunUi) {
        s.added.filter { it.state == AddedWords.State.Left && it.over == false }.forEach { lookedBack += it.id } // its end has looked just now
        val transcript = s.transcript
        if (transcript == null) {
            merged[t.localId] = true; liveKept[t.localId] = true; unread = true; olderThanTasks = true; if (s.pendingSteer != null || s.queuedIfOk) readUndelivered()
            return findLater(t)
        }
        if (!merging.add(t.localId)) return
        scope.launch {
            val before = pages.pageLock.withLock { Triple(history, pages.rowsLoaded, hasOlder).also { applyLatest(transcript, TRANSCRIPT_WINDOW) } }
            // A long task can push its own question out of the fetched window: page back to find it.
            var tries = 0
            while (findTurn(s) == null && hasOlder && tries++ < MAX_RECOVERY_PAGES) { if (!loadOlderNow(TRANSCRIPT_WINDOW)) break }
            if (findTurn(s) == null) {
                hasQuestion(s)?.let { agentHas[t.localId] = it }
                // Couldn't find it (offline, or an enormous task): keep the old history and show the live turn,
                // so nothing is shown twice. Reopening the chat reloads everything.
                pages.history = before.first; pages.rowsLoaded = before.second; pages.hasOlder = before.third; olderThanTasks = true
            }
            finishMerge(t, s)
            findLater(t)
        }
    }
    /** A card without a button: the history is read again, a few times; then when the agent or the app comes back. */
    private fun findLater(t: RunTracker) { if (hasNoButton(t)) scope.launch { for (gap in READ_AGAIN_MS) { kotlinx.coroutines.delay(gap); if (!hasNoButton(t)) break; refreshLatest() } } }

    /** Whether the agent has the question of [s], which [findTurn] didn't find. Null: not known, what is loaded doesn't reach back to it. */
    private fun hasQuestion(s: RunUi): Boolean? {
        val before = sendBoundary[s.localId] ?: s.deferredBoundary?.takeIf { it != app.talaria.data.DeferredRows.SESSION_START }
        return when {
            before != null && history.any { it.key == before } -> false
            // The row from before it is gone, or there are summarised ones: Hermes shortened the chat meanwhile, and the task went on with what it made of it.
            !hasOlder -> before != null || compactedOffered
            before == null && history.firstNotNullOfOrNull { it.timestamp }.let { it != null && it < s.startedAtMs / 1000.0 - 120 } -> false
            else -> null
        }
    }

    /** The history turn for a finished run: only rows newer than what existed at send time can match. */
    private fun findTurn(s: RunUi): String? {
        val rows = visibleHistory
        val turns = AddedRows.marked(Transcript.turns(rows), addedHere).filterNot { it.added } // #223: never what was added to a task
        if (sendBoundary.containsKey(s.localId)) {
            val b = sendBoundary[s.localId]
            val keys = rows.map { it.key }
            // Not loaded yet, or gone (Hermes shortened the chat: every row has a new id): then its time decides.
            val after = if (b == null) 0 else keys.indexOf(b).let { if (it < 0 && hasOlder) return null else it + 1 }
            val newer = keys.drop(after).toSet()
            // Nothing known from before it was sent (an empty chat, or one not loaded yet): then its time decides.
            if (b == null || after > 0) return turns.lastOrNull { it.userKey in newer && it.userText?.trim() == s.userText.trim() && (b != null || AnswerCheck.newEnough(it.startedAt, s.startedAtMs)) }?.key
        }
        val db = s.deferredBoundary
        if (db != null) {
            val keys = rows.map { it.key }
            val after = if (db == app.talaria.data.DeferredRows.SESSION_START) {
                if (rows.size >= TRANSCRIPT_WINDOW) -1 else 0
            } else {
                keys.indexOf(db).let { if (it < 0) -1 else it + 1 } // gone (Hermes shortened the chat: every row has a new id): then its time decides
            }
            if (after >= 0) {
                val newer = keys.drop(after).toSet()
                return turns.lastOrNull { it.userKey in newer && it.userText?.trim() == s.userText.trim() }?.key
            }
        }
        // A restored run (no boundary known): same text, asked around when it started.
        val cutoff = s.startedAtMs / 1000.0 - 120
        // The same words went again later ("Continue from here" twice): a turn from after this task's end is that one's.
        val end = s.endedAtMs?.takeIf { s.userText.trim() in graph.runs.otherQuestions(s) }?.let { it / 1000.0 } ?: Double.MAX_VALUE
        return turns.lastOrNull { it.userText?.trim() == s.userText.trim() && (it.startedAt ?: 0.0) in cutoff..end }?.key
    }

    /** Returns false if the request failed. */
    @androidx.annotation.VisibleForTesting
    internal suspend fun loadOlderNow(limit: Int): Boolean = pages.loadOlderNow(limit, { sessionId?.let { sid -> graph.client(agentId)?.let { it to sid } } }, ::renameFirstTurn)

    /** Until its question is loaded, the first turn is named after its oldest row in [before]: with older rows, what was opened in it goes to its new name. */
    private fun renameFirstTurn(before: List<MessageDto>) {
        val hidden = hiddenRows
        val row = before.firstOrNull { !it.hidden && it.key !in hidden && (it.role == "user" || it.role == "assistant") }?.takeIf { it.role == "assistant" } ?: return
        val old = "a-${row.key}"
        val wraps = wrapped.keys.filter { it.startsWith("$old#") }
        val steps = stepOpen.keys.filter { it.startsWith("$old/") }
        if (logOpen[old] == null && failedOnly[old] == null && wraps.isEmpty() && steps.isEmpty()) return
        val new = Transcript.turns(visibleHistory.takeWhile { it.key != row.key } + row).lastOrNull()?.key?.takeIf { it != old } ?: return
        logOpen.remove(old)?.let { logOpen[new] = it }
        failedOnly.remove(old)?.let { failedOnly[new] = it }
        steps.forEach { k -> stepOpen.remove(k)?.let { stepOpen[new + "/" + k.removePrefix("$old/")] = it } }
        wraps.forEach { k -> wrapped.remove(k)?.let { wrapped[new + "#" + k.substringAfter('#')] = it } }
    }

    private fun finishMerge(t: RunTracker, s: RunUi) {
        val turnKey = findTurn(s)
        if (turnKey != null) {
            keepIfMissing(turnKey, s)
            val footer = footerOf(s)
            // #223: what was added to the task cuts it into several turns: how it ended is said at the last of them.
            val own = turnsNow().let { l -> l.dropWhile { it.key != turnKey }.let { it.take(1) + it.drop(1).takeWhile { t -> t.added } } }
            val whole = own.size == 1; val end = own.last().key
            if (!whole) meta[turnKey] = TurnMeta(sentAtMs = s.sentAtMs)
            meta[end] = TurnMeta(
                footer = footer,
                error = s.error?.takeIf { it is RunError.Failed || it is RunError.RateLimited || it is RunError.Unfinished },
                stopped = s.outcome == RunPhase.Cancelled, restartedAfter = s.finishedSteps.takeIf { _ -> s.cutShort },
                workedMs = s.endedAtMs?.let { it - s.startedAtMs }.takeIf { whole },
                liveLog = if (whole) s.log else maxOf(s.log, own.flatMap { it.log }, compareBy { app.talaria.run.ownSteps(it).size }), part = !whole && own.any { it.log.isNotEmpty() }, provider = ModelCatalog.wentWith(s, graph.models.options.value[agentId]),
                sentAtMs = s.sentAtMs.takeIf { whole }, repliedAtMs = s.repliedAtMs,
            )
            ReplyDetails.of(s, footer)?.let { d ->
                keepDetails(end, d)
                for (o in own.dropLast(1)) d.stepMs.filterKeys { id -> o.log.any { it.id == id } }.takeIf { it.isNotEmpty() }?.let { keepDetails(o.key, ReplyDetails(stepMs = it)) }
            }
            for (o in own) logKey(t.localId, o.key).let { k ->
                (logOpen[k] ?: logOpen[t.localId])?.let { logOpen[o.key] = it }
                (failedOnly[k] ?: failedOnly[t.localId])?.let { failedOnly[o.key] = it } // the log stays as the owner left it, only the failed steps too
            }
            // What was opened in the task stays open in the turn that has it now. The live log has one row for a name used twice: the first of them.
            for ((k, on) in stepOpen.filterKeys { it.startsWith("${t.localId}/") }) {
                val id = k.removePrefix("${t.localId}/")
                stepOpen[own.firstNotNullOfOrNull { o -> o.log.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { i -> "${o.key}/${app.talaria.ui.chat.eachNamed(o.log)[i].id}" } } ?: "$end/$id"] = on
            }
            // READ-5: a log being read stays as it is, its chapters open.
            own.filter { logOpen[it.key] == true }.forEach { o -> app.talaria.ui.chat.Chapters.of(app.talaria.ui.chat.eachNamed(o.log))?.forEach { stepOpen["${o.key}/${it.id}"] = true } }
            sentAgain[t.localId]?.let { sentAgain[end] = it }
            wrapped.filterKeys { it.startsWith("${t.localId}#") }.forEach { (k, on) -> wrapped[end + "#" + k.substringAfter('#')] = on } // and Wrap
            if (s.outcome == RunPhase.Done) whoAnswered(end, s) else sessionId?.let { sid -> graph.client(agentId)?.let { c -> graph.scope.launch { try { graph.seen(agentId, sid, c.getSession(sid).message_count) } catch (_: ApiException) { } } } }
            tookOver[end] = t.localId
            merged[t.localId] = true
            letGo(t)
        } else {
            merged[t.localId] = true // the question isn't in history: keep showing the overlay as the finished turn
            liveKept[t.localId] = true
        }
        if (s.pendingSteer != null || s.queuedIfOk) readUndelivered()
        settleAdded()
    }

    /** The turn takes the live one's place in the same frame, so it must hold what could be read there. */
    private fun keepIfMissing(turnKey: String, s: RunUi) {
        val turns = turnsNow()
        val from = turns.indexOfFirst { it.key == turnKey }
        // Its own turns: a steer or a notice starts a new one, the question of another task ends them.
        val others = graph.runs.otherQuestions(s)
        val own = turns.drop(from).let { l -> l.take(1) + l.drop(1).takeWhile { t -> t.added || !t.startsTask && t.userText?.trim().let { it == null || it !in others } } }
        val text = AnswerCheck.unsaved(own, s)
        settle(kept, s.localId, text?.let { KeptReply(s.userText, s.startedAtMs, it, own.last().key, cut = s.outcome != RunPhase.Done, repliedAtMs = s.repliedAtMs, sentAtMs = s.sentAtMs) })
    }

    /**
     * A finished run's footer, wherever its reply is shown. The run itself says who answered (Hermes's `runtime`, #15):
     * that decides. Only without it is the chat's record asked afterwards (whoAnswered).
     */
    fun footerOf(s: RunUi): Footer {
        val served = s.runtime?.model?.takeIf { it.isNotBlank() }
        val requested = asked(s)
        val other = served != null && requested != null && !sameModel(served, requested)
        return Footer(served ?: requested ?: choice.model, other, s.usage?.tokens, s.usage?.cost, answeredInstead = requested?.takeIf { other })
    }

    private fun keepDetails(turnKey: String, d: ReplyDetails) {
        details[turnKey] = d
        sessionId?.let { sid -> val a = agentId; graph.scope.launch(graph.cacheIo) { graph.cache.putDetails(a, sid, turnKey, d) } }
    }

    /** The model a run was meant to use: the one it named, or the agent's own. */
    private fun asked(s: RunUi) = (s.requestedModel?.takeIf { it.isNotBlank() } ?: s.runtime?.requested?.model?.takeIf { it.isNotBlank() } ?: graph.models.options.value[agentId]?.model)?.takeIf { it.isNotBlank() }


    /** Without the run's own word on it (an older Hermes), the chat's record says which model answered. */
    private fun whoAnswered(turnKey: String, s: RunUi) {
        val sid = sessionId ?: return
        val client = graph.client(agentId) ?: return
        graph.scope.launch { // the owner may leave at once: the count is still the one they saw
            val look = titleLooks.begin()
            val info = try { client.getSession(sid) } catch (_: ApiException) { return@launch }
            chatInfo = info; recordIn = true; learnTitle(info, look)
            graph.seen(agentId, sid, info.message_count) // its own task's rows are no news
            if (activeRun(graph.runs.trackers.value) != null) return@launch // it may be the next task's by now
            if (!s.runtime?.model.isNullOrBlank()) return@launch // the run said who answered
            val served = info.model?.takeIf { it.isNotBlank() } ?: return@launch
            val asked = asked(s) ?: return@launch
            if (sameModel(served, asked)) return@launch
            meta[turnKey]?.let { m -> meta[turnKey] = m.copy(footer = (m.footer ?: Footer(null, false, null, null)).copy(model = served, fallback = true, answeredInstead = asked)) }
            details[turnKey]?.let { keepDetails(turnKey, it.copy(model = served, fallback = true, asked = asked)) }
        }
    }

    // ------------------------------------------------------------ model loads (#142)

    /** Agents whose `/switch/status` answered anything but a status (404, unreachable): not asked again while this chat is open. */
    private val noSwitch = HashSet<String>()
    val modelOptions get() = graph.models.options

    /**
     * #142: while a task only thinks, asks the agent's model switcher every [app.talaria.ui.chat.LOAD_POLL_MS]; [onLoading] gets the label of the
     * model being loaded, or null. Only for a provider with its own address ([ModelCatalog.switchable]); the first answer that
     * isn't a status ends it for good, and the line stays as it was.
     */
    suspend fun watchLoad(provider: String?, onLoading: (String?) -> Unit) {
        val id = agentId
        if (id in noSwitch || !ModelCatalog.switchable(graph.models.options.value[id], provider)) return
        val client = graph.client(id) ?: return
        while (true) {
            val status = try { client.switchStatus() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { noSwitch += id; onLoading(null); return }
            onLoading(status.loading?.takeIf { it.isNotBlank() }?.let(ModelCatalog::loadLabel))
            kotlinx.coroutines.delay(app.talaria.ui.chat.LOAD_POLL_MS)
        }
    }

    // ------------------------------------------------------------ silent tasks

    /** Minutes without a sign from a running task; 0 = a little while. */
    private val silent = mutableStateMapOf<String, Int>()
    private val looks = HashMap<String, Int>()
    /** The limit the agent reported when the task was sent: the same one later is old news. */
    private val limitBefore = HashMap<String, String?>()
    /** What its agent reports about the provider [s] went out with, whatever has been picked since. */
    fun limitOf(s: RunUi, o: app.talaria.api.ModelOptions? = graph.models.options.value[agentId]) = ModelCatalog.limitOf(s, o)
    private fun limitNow() = ModelCatalog.limit(graph.models.options.value[agentId], sendChoice().provider)?.raw

    /** At most twice per task: asking makes Hermes ask its provider. */
    private suspend fun look(id: String) {
        val n = looks[id] ?: 0
        if (n < 2) { looks[id] = n + 1; graph.models.look(agentId) }
    }

    /**
     * #54: the agent had several tasks in progress when this one went quiet, so replies may be slower. Looked at once per task.
     * Hermes's live count of what its API works on (queued, running, waiting for an approval, stopping) is said as it is:
     * this task may or may not still be one of them, so no "other" tasks are counted. Said only for the silence it was seen in.
     */
    private val inProgress = mutableStateMapOf<String, Int>()
    private suspend fun lookBusy(id: String) {
        if (id in graph.busyLooked) return
        val h = try { graph.client(agentId)?.healthDetailed() } catch (_: ApiException) { null } ?: return
        graph.busyLooked += id // an answered look counts, with or without the count in it
        val n = h.activeApiRuns ?: return
        if (n > 1 && silent.containsKey(id)) inProgress[id] = n
    }

    fun endSilence(id: String) { silent.remove(id) }
    suspend fun watchSilence(id: String) {
        silent.remove(id); inProgress.remove(id) // a silence begun again: what was seen in the last one isn't news
        kotlinx.coroutines.delay(10_000); silent[id] = 0; look(id); lookBusy(id)
        kotlinx.coroutines.delay(50_000); look(id)
        kotlinx.coroutines.delay(60_000)
        var min = 2
        while (true) { silent[id] = min++; kotlinx.coroutines.delay(60_000) }
    }

    /** What to say about the silence, and whether to offer Stop. Hermes doesn't say why, so nothing is guessed. */
    fun silenceWords(id: String, limit: app.talaria.run.ModelLimit?): Pair<String, Boolean>? {
        val min = silent[id] ?: return null
        val new = limit != null && (looks[id] ?: 0) > 0 && limit.raw != limitBefore[id]
        return when {
            new && limit!!.resetsAtMs != null -> "${limit.provider}'s limit is reached until ${app.talaria.run.Failure.moment(limit.resetsAtMs)}. Stop to choose another model." to true
            new -> "${limit!!.provider} reports a limit. Stop to choose another model." to true
            inProgress[id] != null && min < 2 -> "${agent?.name ?: "The agent"} has ${inProgress[id]} tasks in progress, so replies may be slower." to false
            min >= 2 -> ("No reply yet ($min min)." + (limit?.let { " ${it.provider} reported a limit earlier." } ?: "")) to false
            else -> null
        }
    }

    /** Text that has to be sent again by hand: in the box, unless something else is there. It stays in its bubble too. */
    fun keepInBox(text: String) { if (draft.isBlank()) draft = text }

    /** #108: "Continue from here" only words the follow-up, after anything typed already; the owner sends it (or doesn't). */
    fun continueFromHere() { if (CONTINUE !in draft) draft = Drafts.joined(draft, CONTINUE) }

    // ------------------------------------------------------------ CMP-1: an approval that ran out while the owner was away

    /** Dismissed in this chat, as read from the phone. Null: not read yet, so nothing is shown that may have been dismissed. */
    private var missedSeen by mutableStateOf<Pair<String, Set<String>>?>(null)
    private val missedHere by androidx.compose.runtime.derivedStateOf {
        MissedApprovals.ofLast(visibleHistory)
    }
    /** The first request missed in the chat's last task that wasn't dismissed, and how many there are. */
    val missed: Pair<Missed, Int>? get() {
        val key = sessionId?.let { chatKey(agentId, it) } ?: return null
        val seen = missedSeen?.takeIf { it.first == key }?.second ?: return null
        return missedHere.filter { it.id !in seen }.let { l -> l.firstOrNull()?.to(l.size) }
    }
    /** Asked for when there is something to show. */
    suspend fun readMissed() {
        val key = sessionId?.let { chatKey(agentId, it) } ?: return
        if (missedHere.isNotEmpty() && missedSeen?.first != key) missedSeen = key to (try { graph.store.missedSeen(key) } catch (_: java.io.IOException) { return })
    }
    fun dismissMissed(m: Missed) {
        val key = sessionId?.let { chatKey(agentId, it) } ?: return
        missedSeen = key to (missedSeen?.takeIf { it.first == key }?.second.orEmpty() + m.id)
        graph.scope.launch { try { graph.store.setMissedSeen(key, m.id) } catch (_: java.io.IOException) { } } // a full phone: gone until the chat is opened again
    }
    /** Only words for the box, after anything typed already; the owner sends them (or doesn't). */
    fun askAgain() { if (ASK_AGAIN !in draft) draft = Drafts.joined(draft, ASK_AGAIN) }

    /** DEC-8: the task "Continue from here" was tapped on, until the agent says how it ended. */
    var goingOn by mutableStateOf<String?>(null)
        private set
    /**
     * DEC-8: closes the task a restart stopped, then words the follow-up in the box; sends nothing. The agent had finished it after
     * all: its answer shows, and the box is left alone. [onBox]: the words are there.
     */
    fun goOnAfterRestart(t: RunTracker, onBox: () -> Unit) {
        if (goingOn != null) return
        goingOn = t.localId
        scope.launch {
            try {
                val name = agent?.name ?: "the agent"
                if (t.resolveUnknown() == RunTracker.Result.Failed) return@launch toaster.show("Couldn't reach $name. Try again.")
                val ended = kotlinx.coroutines.withTimeoutOrNull(RESTART_ENDS_MS) { t.state.first { it.outcome != null } }
                if (ended == null) toaster.show("The task isn't closed yet. Try again.") // it was reached: only its end isn't in
                else if (ended.cutShort) { continueFromHere(); onBox() }
            } finally { goingOn = null }
        }
    }
    /** #55: [quote] of the agent's words at the start of the box, framed as Hermes frames a reply; what's written stays after it. */
    fun askAbout(quote: String) { draft = ReplyQuote.withQuote(draft, quote) }

    /** For runs sent from this screen: the last history row that existed when you pressed Send. */
    private val sendBoundary = mutableMapOf<String, String?>()

    fun liveOverlayKeyCut(live: List<RunUi>): List<MessageDto> {
        val rows = visibleHistory
        // While a run is live, history rows from its user message on are covered by the overlay.
        val first = live.filter { !it.synced || merged[it.localId] != true }.minByOrNull { it.startedAtMs } ?: return rows
        if (sendBoundary.containsKey(first.localId)) {
            // Hide only this run's own question (and what follows it) if it shows up after what existed at
            // send time; repeating an earlier question, or a previous task merging late, hides nothing.
            val b = sendBoundary[first.localId]
            val from = if (b == null) 0 else rows.indexOfFirst { it.key == b }.let { if (it < 0) return rows else it + 1 }
            val own = (from until rows.size).firstOrNull { i -> rows[i].role == "user" && Parts.read(rows[i].text).text.trim() == first.userText.trim() && (b != null || AnswerCheck.newEnough(rows[i].timestamp, first.startedAtMs)) }
            return if (own != null) rows.subList(0, own) else rows
        }
        // #181: reopened or restored mid-retry with a confirmed pre-send boundary — cover only rows strictly after that boundary.
        val db = first.deferredBoundary
        if (db != null) {
            val from = if (db == app.talaria.data.DeferredRows.SESSION_START) {
                if (rows.size >= TRANSCRIPT_WINDOW) -1 else 0
            } else {
                rows.indexOfFirst { it.key == db }.let { if (it < 0) -1 else it + 1 }
            }
            if (from >= 0) {
                val own = (from until rows.size).firstOrNull { i -> rows[i].role == "user" && Parts.read(rows[i].text).text.trim() == first.userText.trim() }
                return if (own != null) rows.subList(0, own) else rows
            }
        }
        // No boundary known: fail open and cut only from the single latest matching user row (never walk back into earlier turns).
        val cutoff = first.startedAtMs / 1000.0 - 300
        val idx = rows.indexOfLast { it.role == "user" && it.key !in addedRows && Parts.read(it.text).text.trim() == first.userText.trim() && (it.timestamp ?: 0.0) >= cutoff }
        return if (idx >= 0) rows.subList(0, idx) else rows
    }

    /** Counts reads and what the owner does with the notice: a read that comes back after a newer one, or after Dismiss or Send now, is old. */
    private var undeliveredAsked = 0
    /** The chat's own record, saved with the end of its task (docs/SENDING.md): this screen only reads it. */
    private fun readUndelivered() {
        val key = sessionId?.let { chatKey(agentId, it) } ?: return
        val asked = ++undeliveredAsked
        scope.launch { runCatching { graph.store.undelivered(key) to graph.store.held(key) }.onSuccess { (s, h) -> if (asked == undeliveredAsked) { undelivered = s; heldBack = h } } }
    }

    /** "Didn't reach the agent in time": send it now, or dismiss it. Either way it's cleared everywhere. */
    fun sendUndelivered() { undoSend(); val t = undelivered ?: return; dispatch(t, From.Undelivered) } // #57: a waiting send is taken back first
    /** #108: the held follow-up: sent as a message now, back into the box (after what is there) in one write, or let go of. */
    fun sendHeld() { undoSend(); val t = heldBack ?: return; dispatch(t, From.Held) }
    fun editHeld(onDone: (Drafts.Moved) -> Unit) {
        val t = heldBack ?: return
        val key = sessionId?.let { chatKey(agentId, it) } ?: return
        // The app's scope: a write cut short by leaving the chat would skip putting the box back, and the words would be in both.
        graph.scope.launch {
            val moved = graph.drafts.move(key, from = Waiting.Held(key, t)) { it.copy(text = Drafts.joined(it.text, t)) }
            if (moved == Drafts.Moved.Yes) left(From.Held) else readUndelivered() // gone or grown meanwhile, or not saved: as it is now
            onDone(moved)
        }
    }
    fun dismissHeld() {
        val t = heldBack ?: return
        undeliveredAsked++
        heldBack = null
        dismissed(t) { graph.store.dismissHeld(it, t) }
    }

    fun dismissUndelivered() {
        val t = undelivered ?: return
        undeliveredAsked++
        undelivered = null
        dismissed(t) { graph.store.dismissUndelivered(it, t) }
    }

    // ---- WRITE-9: removed, with Undo (docs/SENDING.md)

    /** Outlives this screen. Undo is offered only for what storage has let go of: sent or moved by another screen meanwhile, or not saved, the card shows what there is now. */
    private fun dismissed(words: String, letGo: suspend (chat: String) -> Boolean) {
        val key = sessionId?.let { chatKey(agentId, it) } ?: return
        val one = Removed(words) { key }
        graph.scope.launch {
            try { if (letGo(key)) graph.removals.tell(listOf(one), toaster) } catch (_: java.io.IOException) { toaster.show("Couldn't save. Try again.") }
            readUndelivered()
        }
    }

    /** The × on the queued chip: [shown] is what it showed, behind [t]. */
    fun removeQueued(t: RunTracker, shown: String) {
        val one = Removed(shown) { boxOf(t) }
        graph.scope.launch {
            when (t.clearQueue(shown)) {
                RunTracker.Cleared.Removed -> graph.removals.tell(listOf(one), toaster)
                RunTracker.Cleared.Taken -> toaster.show(if (t.state.value.let { it.queuedIfOk && !it.clean }) KEPT_BELOW else ALREADY_SENT)
                RunTracker.Cleared.Gone -> Unit
                RunTracker.Cleared.NotSaved -> toaster.show("Couldn't save. Try again.")
            }
        }
    }
    /** The box of [t]'s chat. A new chat's, until this screen has taken in its id: what is typed there moves along then. */
    private fun boxOf(t: RunTracker): String = t.state.value.let { s ->
        if (scope.isActive && sessionId == null && t.localId in myRuns) draftKey
        else s.sessionId?.let { chatKey(s.agentId, it) } ?: Drafts.newChat(s.agentId)
    }
    /** Set while the box is drawn: puts the cursor in it. */
    var toBox: (() -> Unit)? = null
    /** Removed words are back in this chat's box. False: it isn't seen (a sheet is over it, say), or it holds the answer to a question (they are in the message, not in that). */
    fun wordsBack(): Boolean { if (answering != null || covered) return false; return toBox?.invoke() != null }

    // ------------------------------------------------------------ sending (docs/SENDING.md)

    /** The chat's live run, including one still being accepted (no run id yet): further input waits for it. */
    fun activeRun(all: List<RunTracker>): RunTracker? =
        trackers(all).lastOrNull { it.state.value.outcome == null && !it.state.value.sendFailed }

    /** Where the words are until they belong to a message: [Nowhere], they are sent again and stay where they are shown. */
    private enum class From { Box, Undelivered, Held, Nowhere, /** A button of an answer card ([sendCard]): its words belong to no box, and go as a message of their own or not at all. */ Card }

    /** Where the words wait in storage until they are sent: none for the box (it is saved as the box). */
    private fun waiting(from: From, key: String, words: String): Waiting? = when (from) { From.Undelivered -> Waiting.Undelivered(key, words); From.Held -> Waiting.Held(key, words); else -> null }
    /**
     * The chat's task for a new message. What was queued goes on as the next task, which this screen may not have taken in yet: the chat has
     * one all the same, and never two side by side. One that is over counts while what waits behind it is still to go out, not if that will be kept back.
     */
    private fun current(): RunTracker? = (activeRun(graph.runs.trackers.value) ?: sessionId?.let { graph.runs.running(agentId, it) })
        ?.takeIf { t -> t.state.value.let { it.error !is RunError.Compressing && !(it.outcome != null && it.queuedIfOk && !it.clean) } }

    /** Composer send (§6.2, §7.7, §7.8). With undo send (#57), it waits first; see [hold]. [seen] (WRITE-2): what Send was drawn to do at the tap, whatever its task has come to since. */
    fun send(seen: Plan = plan()) {
        if (cardWait != null) return toaster.show(ONE_WAITS) // the box keeps its words
        if (holding != null) return
        // What can't go (nothing in it, a quote alone, something still being read) says so at once, not after the wait.
        if (agent?.undoSend != true || attaching > 0 || (ReplyQuote.split(draft).second.isBlank() && files.isEmpty()) || seen.goes == Goes.Now && tooLongToAdd(draft.trim())) return dispatch(draft, From.Box, seen)
        // The words stay the box's until the wait is over (SENDING.md: one owner): Undo, leaving the chat or a killed app leave
        // them there, unsent. Only the box as it was when Send was tapped goes; one that changed meanwhile isn't sent.
        deniedFollowUp = null // #153: the owner has said what to do next (Undo leaves the box as it was, without them)
        val was = Triple(agentId, draft, files) // the same box, also when a new chat gets its id meanwhile; another agent's is another one
        holding = graph.undoMs; sending = kept(seen)
        hold = scope.launch {
            // Real time (not the screen's frame clock): the same on a phone, and a test's clock can't skip it.
            val end = System.nanoTime() + graph.undoMs * 1_000_000
            while (true) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                holding = left
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(minOf(left, 250)) }
            }
            val goes = sending ?: seen
            holding = null; hold = null; sending = null
            if (Triple(agentId, draft, files) == was) dispatch(draft, From.Box, goes) else toaster.show("Nothing was sent: the box changed meanwhile.")
        }.also { graph.drafts.leaving(it, { draftKey }, ::undoSend) }
    }
    /** #57: Send was tapped and it's waiting to go: how long is left (ms). Null: nothing is waiting. */
    var holding by mutableStateOf<Long?>(null)
        private set
    private var hold: kotlinx.coroutines.Job? = null
    /** #57: the words stay in the box, unsent. (Leaving the chat ends the wait too: its scope goes; UndoSendTest.leavingTheChatLeavesItInTheBox.) */
    fun undoSend() { hold?.cancel(); hold = null; holding = null; sending = null; undoCard() }

    // ---- a tapped button of an answer card (docs/SENDING.md). With the switch off [cardOpen] is null, and nothing here does anything.

    /** Waiting to go: the button's [words], for the card under [reply] in this chat. Nothing else holds them: gone with the screen, they were never sent. [seen]: some of its Undo is on screen. */
    class CardWait internal constructor(internal val agent: String, internal val chat: String, val reply: String, val words: String, internal val seen: () -> Boolean)
    var cardWait by mutableStateOf<CardWait?>(null)
        private set
    /** How long is left (ms). */
    var cardLeft by mutableStateOf(0L)
        private set
    private var cardHold: kotlinx.coroutines.Job? = null
    private fun undoCard() { cardHold?.cancel(); cardHold = null; cardWait = null }

    /**
     * The newest reply, if it ends with a card whose buttons can be tapped now; else null. Only here is that decided: for what is drawn, for the
     * tap, all through the wait and once more under the lock the message starts under. [starting]: asked there, where [moving] is this message's own.
     */
    fun cardOpen(live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, starting: Boolean = false): String? =
        if (!graph.answerCards.value) null else replyAtRest(live, turns, starting) { !it.card?.buttons.isNullOrEmpty() }

    /** The newest reply, whole, in a chat where nothing runs, waits or asks, if it [offers] something; else null. For a card's buttons and for the suggestion alike. */
    private fun replyAtRest(live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, starting: Boolean, offers: (CardedReply) -> Boolean): String? {
        if (agent == null || moving && !starting) return null
        val sid = sessionId ?: return null
        // Working, waiting for an approval or an answer, being sent, with something queued; another screen's too, before this one has taken it in.
        if (activeRun(graph.runs.trackers.value) != null || graph.runs.running(agentId, sid) != null || graph.runs.forChat(agentId, sid).any { it.localId !in myRuns }) return null
        if (undelivered != null || heldBack != null || maybeAdded().isNotEmpty() || looseAdded(live.map { it.second.localId }).isNotEmpty()) return null
        val last = live.lastOrNull()?.second
        val reply = if (last != null) last.takeIf { it.clean && it.prompts.isEmpty() && liveKept[it.localId] != true }?.finalText
            else turns.lastOrNull()?.takeIf { t -> serverSynced && !showingSaved && t.endsWithAnswer && !t.cut && !t.goesOn && t.notice.isBlank() && meta[t.key].let { it == null || it.error == null && !it.stopped && it.restartedAfter == null } && offers(asRead(t.answer.trim())) && agentHasIt(t) }?.answer
        return reply?.trim()?.takeIf { it.isNotEmpty() && offers(asRead(it)) }
    }
    /** #193: nothing in this chat runs, waits, asks, or came back unsent: the next chat to read may be offered under it. A send that can still be undone is no reason: leaving takes it back. */
    fun restsHere(live: List<Pair<RunTracker, RunUi>>): Boolean {
        val sid = sessionId ?: return false
        if (agent == null || moving || loadError != null || live.any { (_, s) -> s.outcome == null || s.sendFailed || s.prompts.isNotEmpty() } || graph.runs.running(agentId, sid) != null) return false
        // Of a missed request it may not be known yet whether it was dismissed: until then it counts.
        if (missedHere.isNotEmpty() && (missedSeen?.first != chatKey(agentId, sid) || missed != null)) return false
        return undelivered == null && heldBack == null && closedAnswers(emptyList()).isEmpty() && maybeAdded().isEmpty() && looseAdded(live.map { it.second.localId }).isEmpty()
    }
    /** The agent has sent the chat's newest messages: this is its end. */
    val endHere: Boolean get() = serverSynced && !showingSaved && loadError == null
    /** The last one is remembered: it is asked again and again while one waits, and each time the chat is drawn. */
    private var lastRead: Pair<String, CardedReply>? = null
    private fun asRead(reply: String): CardedReply = lastRead?.takeIf { it.first == reply }?.second ?: AnswerCards.read(reply).also { lastRead = reply to it }
    /** The agent has this reply in its own history: one only the phone kept is an offer the agent knows nothing of. */
    private fun agentHasIt(t: Turn): Boolean {
        if (kept.isEmpty()) return true
        looked?.let { (turn, rows, has) -> if (turn === t && rows === history) return has } // the screen asks each time it is drawn, for the same turn
        return turnsNow().any { it.key == t.key && it.answer == t.answer }.also { looked = Triple(t, history, it) }
    }
    private var looked: Triple<Turn, List<MessageDto>, Boolean>? = null
    /** As it is at this moment (what is drawn can be a frame behind). */
    private fun cardOpen(starting: Boolean = false): String? = liveRuns(graph.runs.trackers.value).let { cardOpen(it, shownTurns(it), starting) }
    private fun stands(w: CardWait, starting: Boolean = false) = agentId == w.agent && sessionId == w.chat && cardOpen(starting) == w.reply

    /** A button of the card under [reply] was tapped: always 5 s to undo it, then its [words] go as an ordinary message, never into a task or behind one. The box isn't touched. [seen]: see [CardWait]. */
    fun sendCard(reply: String, words: String, seen: () -> Boolean) {
        if (cardWait != null || holding != null) return toaster.show(ONE_WAITS)
        if (cardOpen() != reply || words !in AnswerCards.read(reply).card?.buttons.orEmpty()) return
        val w = CardWait(agentId, sessionId ?: return, reply, words, seen)
        cardLeft = graph.undoMs; cardWait = w
        cardHold = scope.launch {
            val end = System.nanoTime() + graph.undoMs * 1_000_000 // real time, as in [send]
            var unseen = 0; var shown = false
            while (true) {
                if (!stands(w)) return@launch cardGone()
                // #57's rule: it goes only while its Undo can be seen. Looked at twice, as the button changes rows when a task joins the history; never sent on a look that missed it.
                if (w.seen()) { unseen = 0; shown = true } else if (++unseen > if (shown) 1 else 4) return@launch cardGone(CARD_UNSEEN) // (a slow phone may take a moment to draw it)
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0 && unseen == 0) break
                cardLeft = left.coerceAtLeast(0)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(left.coerceIn(50, 250)) }
            }
            val a = agent ?: return@launch cardGone()
            cardHold = null; cardWait = null
            deniedFollowUp = null
            startRun(a, words, From.Card, words, still = { stands(w, starting = true).also { if (it) sends++ } }) // counted (the chat goes to its end) only once it does go
        }
    }
    /**
     * 0.0.5: what the newest reply suggests to type next, while the box is an ordinary message's with nothing in it, nothing on its way into it and
     * nothing waiting to go; else null. Worked out from the chat each time, never stored: with the reply or the chat, it is gone.
     */
    fun suggestion(live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>): String? {
        if (!graph.suggestNext.value || !graph.drafts.loaded || draft.isNotEmpty() || files.isNotEmpty() || attaching > 0 || holding != null || cardWait != null || answering != null || deniedFollowUp != null) return null
        return replyAtRest(live, turns, starting = false) { it.next != null }?.let { asRead(it).next }
    }
    /** Space, or a tap on its label: the suggestion that was shown becomes the box's words, if it still is one at this moment. Nothing is sent. False: nothing was done. */
    fun useSuggestion(shown: String): Boolean = (liveRuns(graph.runs.trackers.value).let { suggestion(it, shownTurns(it)) } == shown).also { if (it) draft = shown }

    /** What the button was under isn't the newest reply any more, or something else began: nothing goes. */
    fun cardGone(why: String = CARD_GONE) { if (cardWait != null) { undoCard(); toaster.show(why) } }

    /** [seen]: what Send was drawn to do with the box. Words from elsewhere go into the task that runs, if it can take them: the box's choice is never for them. */
    private fun dispatch(words: String, from: From, seen: Plan? = null, again: Again? = null) {
        val after = seen?.takeIf { it.ifOk }?.task // the one that has to succeed
        val with = if (from == From.Box) files else emptyList()
        // Also before the first one has arrived: the message never goes without what is on its way into it.
        if (from == From.Box && attaching > 0) { toaster.show("Still reading what you attached."); return }
        // #55: a quote ("Ask about this") alone isn't a message; with one, it stays framed at the start.
        val (quote, said) = ReplyQuote.split(words.trimStart())
        val body = said.trim().ifEmpty {
            if (with.isNotEmpty()) Parts.NO_WORDS else { if (quote != null) toaster.show("Add your question about it."); return }
        }.let { if (quote != null) ReplyQuote.withQuote(it, quote) else it }
        val a = agent ?: return
        if (from == From.Box && words == closing && with.isEmpty()) { // with something attached since, it isn't that message
            current()?.takeIf { it.state.value.lost }?.closeRestarted() // the app may have given up on that; does nothing while it is at it
            return toaster.show(SENDS_ONCE_CLOSED)
        }
        // The task of the message before it is listed only once that is saved: not seen, this would start a second one, in a new chat a second chat.
        if (moving) {
            // Send tapped again: the box as it is now. Anything else has to wait its turn, and says so.
            if (behind != null && !(from == From.Box && behindFrom == From.Box)) toaster.show("Still saving your last message. Please try again.")
            else { behind = { dispatch(words, from, seen, again) }; behindFrom = from }
            return
        }
        // DEC-10: while the task waits for an answer nothing is added to it, whoever sends it; nor does anything leave the box, whatever is chosen for it.
        if (from != From.Held && waitsFor() != null) return sayAnswerFirst(from == From.Box)
        // #153 review: every send (the box, /retry, Send now) is the owner saying what to do next: the Deny's suggestions go.
        deniedFollowUp = null
        // #181: sending a new message cancels any pending automatic compression retry in this chat.
        trackers(graph.runs.trackers.value).filter { it.state.value.error is RunError.Compressing }.forEach { it.cancelRetry() }
        val live = current()
        // Into a task only if it is the one Send was drawn for; whatever has changed since, the words go after what runs. A held follow-up was for after its task too.
        val goes = seen ?: planFor(live, null)
        val into = from != From.Held && goes.goes == Goes.Now && live != null && live === goes.task && live.state.value.let { it.outcome == null && !it.lost && canAdd(it) }
        if (with.isNotEmpty()) {
            // A running task drops attachments without a word, and the queue carries words only.
            if (live != null) { toaster.explain(if (live.state.value.lost) ATTACHED_AFTER_RESTART else ATTACHED_WAITS); return }
            tooMuch(with)?.let { toaster.explain(it); return }
            val gone = with.filter { !graph.attached.has(it) } // not decrypting up to 10 pictures on the main thread at Send
            if (gone.isNotEmpty()) { gone.forEach { detach(it) }; toaster.explain("${gone.joinToString { it.name }}: no longer on the phone. Add it again."); return }
        }
        val tooLong = with.isEmpty() && into && tooLongToAdd(body)
        // Words in the box stay there for the owner to choose; "Send again" or undelivered words aren't in the box, so they go after it.
        if (tooLong && from == From.Box) { mode = ComposeMode.Queue; toaster.explain("Too long to add to the running task. Tap Send to send it when it's done."); return }
        // #108: the task it was to wait for has ended already (during the undo wait, or just before the tap): judged now. One whose
        // send failed never ran. One still checking its reply (an empty one fails it) is judged by its finish, under its lock.
        val was = after?.state?.value
        val judging = was != null && !was.sendFailed && was.error !is RunError.Compressing && (was.outcome == null || was.clean && !was.synced)
        if (was != null && !judging && !was.clean) { if (with.isEmpty()) keepBack(after!!, body, words, seen?.made) else toaster.explain(ATTACHED_WAITS); return }
        if (judging && with.isNotEmpty()) { toaster.explain(ATTACHED_WAITS); return } // the queue carries words only
        sends++
        when {
            judging && was?.outcome != null -> queueOrSend(after!!, a, body, from, words, ifOk = true, made = seen?.made)
            with.isNotEmpty() -> startRun(a, body, from, words, with, made = seen?.made)
            live == null -> startRun(a, body, from, words, again = again, made = seen?.made)
            // DEC-8: a restart stopped that task, so nothing can be added to it. It is closed, and this goes after it.
            live.state.value.lost -> { queueOrSend(live, a, body, from, words, ifOk = judging, again = again, made = seen?.made); live.closeRestarted() }
            into && !tooLong -> addTo(live, a, body, from, words, again)
            else -> queueOrSend(live, a, body, from, words, ifOk = judging, again = again, made = seen?.made)
        }
    }

    /**
     * Hermes cuts an addition longer than 65,536 characters without a word and answers as if it had it all
     * (tried on a real Hermes). Counted as Hermes (Python) counts: by code point, so an emoji is one.
     */
    private fun tooLongToAdd(body: String) = body.codePointCount(0, body.length) > 65_536

    /** Only the box the owner sent: typed, sent from another screen or something attached meanwhile (also if it is still being read), nothing happens. */
    private fun asItWas(from: From, words: String, with: List<Attached> = emptyList()): (app.talaria.data.ChatDraft) -> Boolean = { from != From.Box || (it.text == words && it.files == with && attaching == 0) }
    private fun taken(from: From): (app.talaria.data.ChatDraft) -> app.talaria.data.ChatDraft = { if (from == From.Box) it.copy(text = "", files = emptyList()) else it }
    /** The words went where they were sent, and what was chosen for them ([made], WRITE-2) with them; the box may be on its next message by now. */
    private fun left(from: From, made: Later? = null) { if (made != null && later === made) later = null; if (from == From.Undelivered) { undeliveredAsked++; undelivered = null }; if (from == From.Held) { undeliveredAsked++; heldBack = null } }
    private fun why(m: Drafts.Moved) = toaster.explain(if (m == Drafts.Moved.Changed) "Nothing was sent: the box changed meanwhile." else "Not sent: the phone couldn't save it. Nothing is lost.")
    /** Not moved: words from the box say why; words kept outside it that went or grew meanwhile (another screen, a double tap) show as they are now. */
    private fun notMoved(from: From, m: Drafts.Moved) = if (from == From.Box || m == Drafts.Moved.NotSaved) why(m) else readUndelivered()

    /** #108: "If it succeeds", and [after] didn't: the words leave the box for the kept-back card, in one write. */
    private fun keepBack(after: RunTracker, body: String, words: String, made: Later?) {
        val key = (sessionId ?: after.state.value.sessionId)?.let { chatKey(agentId, it) } ?: return toaster.show("Not sent: the task didn't succeed.")
        graph.scope.launch {
            val moved = graph.drafts.move(draftKey, hold = key to body, asItWas = asItWas(From.Box, words), change = taken(From.Box))
            if (moved == Drafts.Moved.Yes) { left(From.Box, made); readUndelivered() } else why(moved)
        }
    }

    /** To the running task: saved, posted once, and whatever isn't certain stays as "may have been added". Outlives this screen. */
    private fun addTo(live: RunTracker, a: AgentConfig, body: String, from: From, words: String, again: Again? = null) {
        again?.placing = true
        val s = live.state.value
        val key = (sessionId ?: s.sessionId)?.let { chatKey(agentId, it) } ?: draftKey
        val one = app.talaria.data.Addition(java.util.UUID.randomUUID().toString(), body, s.localId, s.userText, System.currentTimeMillis())
        graph.scope.launch {
            val (moved, r) = graph.drafts.add(key, one, waiting(from, key, words), asItWas(from, words), taken(from)) { live.steer(one, history.mapNotNull { it.numericId }.maxOrNull()) }
            again?.at(live.takeIf { moved == Drafts.Moved.Yes && r != Drafts.Added.No }) // unsure if it was added: not posted again either
            if (moved != Drafts.Moved.Yes) { notMoved(from, moved); return@launch }
            left(from)
            when (r) {
                Drafts.Added.Yes -> { toaster.show("Added to the current task"); settleAdded() }
                Drafts.Added.No -> toaster.show("Not added. Your text is back in the box.")
                Drafts.Added.Back -> Unit // the card says it
                else -> graph.settleAddition(live.state.value) // it says so itself, in the chat; unless the task ended while this waited for its answer, and named the words
            }
        }
    }

    // ------------------------------------------------------------ what was added to a task (#223)

    private val addedHere: List<AddedWords> get() = sessionId?.let { graph.added.of(chatKey(agentId, it)) }.orEmpty()
    /** The rows of the history that are messages added to a task. */
    val addedRows: Set<String> get() = addedHere.mapNotNullTo(HashSet()) { it.row }
    /** Added and not in the history (yet), for tasks that aren't shown as [live] turns: those have their own, but for what an earlier task left. */
    fun looseAdded(live: Collection<String>): List<AddedWords> = addedHere.filter { it.open && (it.state == AddedWords.State.Left || it.task !in live) }
    /** For a screen reader: what is added here, and whether it is read. */
    fun addedStates(): Map<String, AddedWords.State> = addedHere.associate { it.id to it.state }
    /** The owner's messages in [turn], each with when it was sent: what Hermes joined is taken apart again. */
    fun saidIn(turn: Turn): List<Pair<String, Long?>> = addedHere.let { all ->
        if (turn.userText == null) emptyList() else if (all.isEmpty() || !turn.added) listOf(turn.userText to turn.sentAtMs) else AddedRows.messages(turn, all, history.mapTo(HashSet()) { it.key })
    }
    /** The part of a live turn's log after the row [part]; null: from its start. */
    fun logKey(task: String, part: String?) = if (part == null) task else "$task/$part"

    private var settling = false
    private var settleAgain = false
    private val lookedBack = HashSet<String>()
    /** What was added to a task that is over: read after all, or surely not (then it is offered to be sent), or still with Hermes for the next one. */
    private fun settleAdded() {
        val key = sessionId?.let { chatKey(agentId, it) } ?: return
        // Not those of a task that still runs or ends: its own end looks. One that is over and stays as a card doesn't look again.
        fun mine() = addedHere.filter { a -> a.open && (graph.runs.trackers.value + trackers(emptyList())).none { it.localId == a.task && !it.state.value.synced } }
        fun unsure() = draftUnsure().filter { a -> trackers(graph.runs.trackers.value).none { it.localId == a.task } }
        if (mine().isEmpty() && unsure().isEmpty()) return
        if (settling) { settleAgain = true; return }
        settling = true
        val client = graph.client(agentId); val sid = sessionId!!
        graph.scope.launch {
            try {
                val rows = history
                val asked = graph.runs.questionsSince(agentId, sid, 0, "")
                // One that only may have been added, with its row in the chat, was: it is that message now, and the notice about it goes.
                unsure().map { AddedWords(it.id, it.words, it.atMs, it.task, asked = it.taskText, unsure = true) }.takeIf { it.isNotEmpty() }?.let { new ->
                    val sure = AddedRows.settle((addedHere + new).sortedBy { it.sentAtMs }, rows, over = true, asked).filter { a -> !a.open && new.any { it.id == a.id } }
                    if (sure.isNotEmpty()) { graph.added.change(key) { it + sure }; sure.forEach { graph.drafts.dropAddition(draftKey, it.id) } }
                }
                suspend fun settle(from: List<MessageDto>) = mine().mapTo(HashSet()) { it.id }.let { ids -> graph.added.change(key) { all -> all.zip(AddedRows.settle(all, from, over = true, asked)) { was, now -> if (was.id in ids) now else was } } }
                settle(rows)
                val left = mine().filter { it.state == AddedWords.State.Waiting || it.over == true || it.id !in lookedBack } // over and still open: its last task's end couldn't look (away, locked), whatever was looked at before
                if (left.isEmpty() || client == null) return@launch
                graph.runs.looking.first { it } // not behind the lock
                val back = try { AddedRows.back(client, sid, left) } catch (_: ApiException) { null } ?: return@launch // as it is now, until the chat is read again
                settle(back); lookedBack += left.map { it.id }
                val ids = left.mapTo(HashSet()) { it.id }
                val end = AddedRows.ended(addedHere, back) { a -> if (a.id in ids) a.over == true else null }
                val now = end.all.associateBy { it.id }
                graph.added.change(key, lost = end.lost.mapTo(HashSet()) { it.id }) { all -> all.map { a -> if (a.id in ids) now[a.id] ?: a else a } }
                if (end.lost.isNotEmpty()) readUndelivered()
            } catch (_: java.io.IOException) { /* a full phone: they stand as they are, and are looked at again */ } finally { settling = false; if (settleAgain) { settleAgain = false; settleAdded() } }
        }
    }

    /** One that was accepted meanwhile is a message of the task. And one of those that nobody can tell about any more. */
    fun maybeAdded(): List<app.talaria.data.Addition> = draftUnsure() + addedHere.filter { it.state == AddedWords.State.Unsure }.map { app.talaria.data.Addition(it.id, it.words, it.task, it.asked, it.sentAtMs) }
    private fun draftUnsure(): List<app.talaria.data.Addition> = graph.drafts.maybeAdded(draftKey).let { l -> if (l.isEmpty()) l else addedHere.mapTo(HashSet()) { it.id }.let { ids -> l.filterNot { it.id in ids } } }
    fun dismissAddition(a: app.talaria.data.Addition) { val key = draftKey; graph.scope.launch { graph.drafts.dropAddition(key, a.id); if (addedHere.any { it.id == a.id }) graph.added.change(key) { l -> l.filterNot { it.id == a.id } } } }

    /** What was sent from the box and waits there until a task that is over has let go of its queue. */
    private var closing: String? = null

    /** Queue behind [live], or send now if it has already ended and taken its queue. One write either way. [ifOk] (#108): only if [live] finishes cleanly. */
    private fun queueOrSend(live: RunTracker, a: AgentConfig, body: String, from: From, words: String, ifOk: Boolean = false, again: Again? = null, made: Later? = null) {
        again?.placing = true
        if (choiceKnown) { keepChoice(); val c = sendChoice(); graph.scope.launch { try { graph.store.updateAgent(a.id) { it.used(c) } } catch (_: java.io.IOException) { } } } else keepLevel()
        val told = live.state.value.lost // SENDS_ONCE_CLOSED is said: "Keep this chat open". (Asked now: once that task has ended it isn't "lost" any more.)
        graph.scope.launch {
            var moved = Drafts.Moved.Yes
            // A new chat that gets its id while this waits for its turn has moved the box: then it is that one. "Changed" has written nothing.
            val write: suspend (RunTracker, String, Boolean) -> Boolean = { t, queued, o ->
                queueFor(t)
                do { val key = draftKey; moved = graph.drafts.move(key, put = { graph.runs.record(t, queued, o) }, from = waiting(from, key, words), asItWas = asItWas(from, words), change = taken(from)) } while (moved == Drafts.Moved.Changed && key != draftKey)
                moved == Drafts.Moved.Yes
            }
            var behind = live
            // Over, with something behind it that goes only if it succeeded: that isn't these words' rule. They wait until that has gone on or is kept back.
            val apart = !ifOk && live.state.value.let { (it.outcome != null || it.lost) && it.queued != null && it.queuedIfOk }
            if (apart) {
                if (told) toaster.show(SENDS_ONCE_CLOSED) // that can take as long as the agent is out of reach
                if (from == From.Box) closing = words
                try { live.state.first { it.outcome != null && (!it.clean || it.queued == null) } } finally { if (from == From.Box) closing = null }
            }
            var q = if (apart) RunTracker.Queued.Ended else live.queueWith(body, ifOk) { w, o -> write(live, w, o) }
            if (q == RunTracker.Queued.Ended) {
                // That run already ended: if it was to finish cleanly and didn't, the words are kept back instead.
                if (ifOk && !live.state.value.clean) return@launch keepBack(live, body, words, made)
                // If another task is running in this chat now, go after it instead.
                val sid = sessionId ?: live.state.value.sessionId
                fun following() = sid?.let { graph.runs.forChat(agentId, it) }.orEmpty().lastOrNull { it !== live && it.state.value.outcome == null && !it.state.value.sendFailed }
                // Its queue is just being handed over: the task that carries it is listed in a moment.
                // Left while it waited in the box ("Keep this chat open"): it stays there, and doesn't go behind that one either.
                fun stays() = apart && told && !scope.isActive
                val next = if (stays()) null else following() ?: if ((!apart || live.state.value.clean) && graph.runs.handedOn(live)) kotlinx.coroutines.withTimeoutOrNull(5_000) { graph.runs.trackers.first { following() != null }; following() } else null
                if (next != null && !stays()) { behind = next; q = next.queueWith(body) { w, o -> write(next, w, o) } }
            }
            if (q != RunTracker.Queued.Ended || !scope.isActive || agent == null) again?.at(behind.takeIf { q == RunTracker.Queued.Yes }, queued = true)
            when (q) {
                RunTracker.Queued.Yes -> left(from, made)
                RunTracker.Queued.Failed -> notMoved(from, moved)
                RunTracker.Queued.Ended -> if (scope.isActive && agent != null) startRun(a, body, from, words, again = again, made = made) // else: nobody is here, and the words are where they were
            }
        }.also { job ->
            // This can wait as long as the agent is out of reach. It is nobody's message any more once the box is another one or this chat was left.
            if (from == From.Box) graph.drafts.leaving(job, { draftKey }, why = { if (live.state.value.let { it.lost && it.phase == RunPhase.Unknown } && !live.closes) NOT_GONE else GOES_ONCE_CLOSED }) { (scope.isActive || !told) && asItWas(from, words)(it) }
        }
    }

    fun startRun(a: AgentConfig, body: String) = startRun(a, body, From.Nowhere, body)

    /** The message is saved and the box emptied in one write, and only then does anything leave the phone. */
    private fun startRun(a: AgentConfig, body: String, from: From, words: String, with: List<Attached> = emptyList(), again: Again? = null, made: Later? = null,
                         /** Asked at the very last moment: no, and nothing is sent. */ still: () -> Boolean = { true }) {
        again?.placing = true
        val key = draftKey
        val deferredBoundary = when {
            sessionId == null -> app.talaria.data.DeferredRows.SESSION_START
            serverSynced && !showingSaved && liveKept.isEmpty() && trackers(graph.runs.trackers.value).none { !it.state.value.sendFailed && merged[it.localId] != true } ->
                history.lastOrNull()?.key ?: app.talaria.data.DeferredRows.SESSION_START
            else -> null
        }
        // #204: the chat's own model isn't known here yet: never another chat's. The task asks the agent for it, then goes.
        val asks = !choiceKnown && sessionId != null
        val sent = if (asks) knownChoice() else sendChoice()
        val t = graph.runs.prepare(a, sessionId, body, sent, with, boundary = deferredBoundary, asksModel = asks)
        if (asks) asking += t.localId
        if (sessionId == null) planned = t.state.value.plannedSessionId
        if (choiceKnown) keepChoice() else keepLevel()
        val boundary = history.lastOrNull()?.key
        val limit = limitNow()
        val scope = graph.scope // what is sent is remembered also when the screen is left right after Send
        moving = true
        graph.scope.launch {
            var next: (() -> Unit)? = null
            var gone = false
            // One door for all of the app's sends, one at a time: two that waited for the same task to end would else both find nothing running, and work side by side.
            val now = graph.starting.withLock {
                if (!still()) { gone = true; moving = false; return@withLock null }
                current()?.let { moving = false; return@withLock it }
                val moved = try { graph.drafts.move(key, put = { graph.runs.record(t) }, from = waiting(from, key, words), asItWas = asItWas(from, words, with), change = taken(from)) } finally { moving = false; next = behind; behind = null }
                if (moved != Drafts.Moved.Yes) { again?.at(null); notMoved(from, moved); return@launch } // [next] isn't sent either: its words are in the box, after these
                left(from, made)
                sendBoundary[t.localId] = boundary; if (!asks) limitBefore[t.localId] = limit
                take(t)
                graph.runs.begin(t)
                again?.at(t)
                null
            }
            if (gone) { next = behind; behind = null; toaster.show(CARD_GONE) }
            else if (now != null) { // another one runs by now: after it
                if (sessionId == null) planned = now.state.value.plannedSessionId
                next = behind; behind = null
                if (with.isEmpty()) { queueOrSend(now, a, body, from, words, again = again, made = made); if (now.state.value.lost) now.closeRestarted() } else toaster.explain(ATTACHED_WAITS)
            }
            next?.invoke()
        }.also { graph.drafts.leaving(it, { draftKey }) }
        scope.launch {
            try {
                graph.store.setLastAgent(a.id)
                graph.store.updateAgent(a.id) { it.copy(lastModel = sent.model ?: it.lastModel, lastProvider = if (sent.model == null) it.lastProvider else sent.provider).used(sent) } // never another model's provider
            } catch (_: java.io.IOException) { } // a full phone forgets what was chosen last, and nothing else
        }
    }

    /** "Ask {agent} instead": the question goes in this chat's own box. An older unsent one moves to the ordinary new chat, below what is there. */
    fun prefill(text: String) {
        if ((graph.drafts[draftKey].unsent || attaching > 0) && (draft != text || files.isNotEmpty() || attaching > 0)) {
            val there = graph.drafts[Drafts.newChat(agentId)].unsent
            graph.drafts.move(draftKey, Drafts.newChat(agentId))
            toaster.explain("What was in this box now waits in your next new chat with ${agent?.name ?: "the agent"}${if (there) ", below what was already there" else ""}.") // KEEP-3: never moved or joined in silence
        }
        draft = text
    }

    /** What ran (the row says; the call may be the `tool_call` bridge) and the whole row behind what [stepOutput] shows, for a patch's colours; none when only a shortened copy is there. */
    fun stepRow(t: app.talaria.run.LogItem.Tool): Pair<String, String>? = t.fullKey?.let { k -> history.firstOrNull { it.key == k } }?.takeIf { it.talaria_cut == null }?.let { (it.tool_name ?: t.tool) to it.text }

    /** Everything history holds for a step (a live step has only its short preview). */
    fun stepOutput(t: app.talaria.run.LogItem.Tool): Pair<String, Int?> {
        val m = t.fullKey?.let { k -> history.firstOrNull { it.key == k } } ?: return t.output to null
        return if (m.talaria_cut != null) m.text to m.talaria_cut else StepOutput.readable(m.text.trim()) to null
    }

    /** With what the chat shows, unless it may have arrived: then exactly as it was (docs/SENDING.md, rule 2). */
    fun retrySend(t: RunTracker) {
        if (!t.state.value.sendFailed) return
        val new = sessionId == null
        // One that failed in another new chat goes as it was written, and the bar shows that, unless something was picked here; its chat has that from now on.
        if (new && !picked) choice = t.choice
        val unsure = unanswered && !choiceKnown // it can name the pick that was refused: it asks for the chat's model again
        if (unsure && !t.posted) asking += t.localId
        graph.runs.retry(t, if (new && !picked) null else if (choiceKnown) sendChoice() else knownChoice().takeIf { picked || unsure }, asks = unsure)
        if (new) { planned = t.state.value.plannedSessionId; keepChoice() }
    }

    /** A message that failed to send goes back into the box. Nothing is sent, and what is being typed stays. */
    fun takeBack(t: RunTracker) {
        if (!graph.runs.claimFailed(t)) return // just tapped "Try again", or tapped twice
        val st = t.state.value
        // Sent again from the box it is a new message: if the first one did arrive, the agent would do it twice.
        if (t.posted) toaster.explain("Your message is back in the box. It may have arrived after all. Check the chat before you send it again.")
        myRuns.remove(t.localId); held.remove(t.localId)
        val to = draftKey
        // In one write: dying in between leaves it in the one or in the other, never in both and never in neither.
        graph.scope.launch {
            var moved = Drafts.Moved.NotSaved
            t.removed { moved = graph.drafts.move(to, remove = graph.runs.records(t)) { it.copy(text = Drafts.joined(Drafts.joined(if (st.files.isEmpty()) st.userText else Parts.ownWords(st.userText), t.state.value.queued.orEmpty()), it.text), files = st.files + it.files) }; moved == Drafts.Moved.Yes }
            when (moved) {
                Drafts.Moved.Yes -> graph.runs.gone(t)
                Drafts.Moved.Changed -> graph.runs.discard(t) // the chat or the agent has gone, and it with them
                Drafts.Moved.NotSaved -> { graph.runs.relist(t); take(t); toaster.explain("The phone couldn't save that. The message is where it was.") }
            }
        }
    }

    enum class TakenBack { Yes, AlreadySent, Held, NotSaved }

    /**
     * 1.10.0: "Take back and edit" on the queued chip. The queued words leave the task and join the box (after what is
     * typed there) in one write, as when a chat is archived: it is never both sent and in the box. If the task has already
     * handed them over, they went as a message and nothing changes.
     */
    suspend fun takeQueuedBack(t: RunTracker): TakenBack {
        // The box is worked out under the task's lock, from its chat: a new chat that got its id meanwhile has moved its box there.
        val words = t.withdrawQueue { w -> val key = t.state.value.sessionId?.let { chatKey(agentId, it) } ?: draftKey; graph.drafts.move(key, put = { graph.runs.record(t, null) }) { it.copy(text = Drafts.joined(it.text, w)) } == Drafts.Moved.Yes }
        val s = t.state.value
        return when { words != null -> TakenBack.Yes; s.queued == null && s.queuedIfOk && s.outcome != null && !s.clean -> TakenBack.Held; s.queued == null -> TakenBack.AlreadySent; else -> TakenBack.NotSaved }
    }

    /**
     * "Send again" under a reply, and `/retry`: while a task runs this goes after it (or into it), like a typed message. [turn] is the one it is
     * tapped under: its words go once until it is known what became of them (SEND-13), however far apart the taps are.
     */
    fun resend(text: String, turn: String? = null) {
        if (turn != null && sentAgain[turn]?.let(::onItsWay) == true) { toaster.show("Already sent, or waiting to be sent."); return }
        if (moving) { toaster.show("Still saving your last message. Please try again."); return }
        undoSend() // #57: a waiting send is taken back first, so this one can't change where it would go
        dispatch(text, From.Nowhere, again = turn?.let { t -> Again(ReplyQuote.split(text).second.trim()).also { sentAgain[t] = it } })
    }

    /** A turn's words, sent again: what they are in now. */
    private class Again(val said: String) {
        /** Being saved, or being put into a task. */
        @Volatile var placing = false
        /** Their own task, the one they were added to, or ([queued]) the one they wait behind. Null: they didn't go. */
        @Volatile var task: RunTracker? = null
            private set
        @Volatile var queued = false
            private set
        fun at(t: RunTracker?, queued: Boolean = false) { task = t; this.queued = queued; placing = false }
    }
    /** By turn, as [logOpen]. Only what this screen sent. */
    private val sentAgain = HashMap<String, Again>()

    /** Not once their task has ended, failed to go, or they were taken out of the queue. */
    private fun onItsWay(g: Again): Boolean {
        if (g.placing) return true
        val t = g.task ?: return false
        val s = t.state.value
        if (!g.queued) return s.outcome == null && !s.sendFailed
        return s.queued?.let { "\n\n${ReplyQuote.split(it).second.trim()}\n\n".contains("\n\n${g.said}\n\n") } == true || graph.runs.handedOn(t)
    }

    /** The phone no longer has what was attached to it: the words go in the box, below what is there (once, however often it is tapped), and the owner decides. */
    fun resendWithout(text: String) {
        undoSend()
        val words = Parts.ownWords(text)
        val (quote, said) = ReplyQuote.split(words); val (quoted, there) = ReplyQuote.split(draft)
        val already = (quote == null || quoted?.contains(quote) == true) && ("\n\n" + there.trim()).endsWith("\n\n" + said.trim())
        if (!already) draft = Drafts.joined(draft, words)
        toaster.explain("What you attached isn't included any more. Add it again if it's needed, then send.")
    }
    fun lastHadFiles(): Boolean = trackers(graph.runs.trackers.value).lastOrNull()?.let { it.state.value.files.isNotEmpty() }
        ?: turnsNow().lastOrNull { it.userText != null && !it.machine && !it.added }.let { it != null && (it.userImages > 0 || it.userFiles.isNotEmpty()) }

    /** Hermes sends a chat's newest pictures again with every message: a provider that refuses one refuses the next message too. */
    fun picturesAbout(): Boolean = trackers(graph.runs.trackers.value).any { r -> r.state.value.files.any { it.kind == Attached.Kind.Picture } } || Transcript.turns(visibleHistory).takeLast(12).any { it.userImages > 0 }

    /** The turn [lastUserText] is from. */
    fun lastTurn(): String? = trackers(graph.runs.trackers.value).lastOrNull()?.localId ?: turnsNow().lastOrNull { it.userText != null && !it.machine && !it.added }?.key

    /** Empty when it was only attachments ([lastHadFiles]). */
    fun lastUserText(): String? =
        (trackers(graph.runs.trackers.value).lastOrNull()?.state?.value?.userText
            ?: turnsNow().lastOrNull { it.userText != null && !it.machine && !it.added }?.userText) // what the owner said, not Hermes's own rows
            ?.let { if (lastHadFiles()) Parts.ownWords(it) else it }

    /** WRITE-12: surely nothing to send again: a new chat, or one whose whole history is in, as the agent has it now, without a message of the owner's. Not sure is no. */
    fun nothingToRetry(): Boolean = isNew || serverSynced && !refreshing && loadError == null && !showingSaved && !hasOlder && !compactedOffered && lastUserText() == null

    // ------------------------------------------------------------ picker

    /** A prefilled new chat ("Ask {agent} instead") that was left unsent shows up in the next ordinary one, if that is empty. */
    private fun adoptLeftover() = graph.drafts.moveIfEmpty(Drafts.newChat(agentId, prefilled = true), Drafts.newChat(agentId))

    /** New chat: agent and model are free until the first send (§7.2). */
    fun pickAgent(id: String) {
        undoSend() // #57: it was waiting to go to the agent it was sent to, not this one
        if (!isNew || id == agentId) return
        // What is attached belongs to this agent's box: there it stays, and there it goes from.
        if (files.isNotEmpty() || attaching > 0) { toaster.show("Take off what you attached to choose another agent."); return }
        val typed = draftKey
        agentId = id; planned = null
        if (!prefilled) adoptLeftover()
        graph.drafts.moveIfEmpty(typed, draftKey) // each agent keeps its own text; only text with nowhere to clash moves along
        val a = agent
        choice = a?.choiceOf(null, null) ?: ModelChoice(null, null, null); picked = false; levelFixed = false; levelKnown = true
        scope.launch { graph.models.load(id) }
    }

    /** WRITE-3: the level shown was picked, sent or queued in this chat. Not yet: the agent's record of the chat, which says since when it is there, may change it. */
    private var levelFixed = false
    /** Its record is in, or the level was picked. Before that, a chat begun elsewhere shows and sends the level of before the update: never saved as the chat's own. */
    private var levelKnown = session == null || session.started_at != null
    /** Something was sent here before that: what its task went with says nothing about the chat's own level. */
    private var levelGuessed = false
    /** The agent's record of the chat, [asked] for when it had taken that many picks from this phone ([ChatPicks.times]): one taken since is newer. */
    private fun learnChoice(info: SessionDto?, asked: Int = shared.times) {
        if (info == null) return
        val p = shared
        recorded = if (asked == p.times) info.model else p.has?.model
        val guessed = !levelKnown; levelKnown = true
        // While a pick with its level waits, the phone has the level of before saved ([keepChoice]).
        if (!levelFixed && !(p.levelPicked && p.waiting.isNotEmpty())) agent?.let { a -> choice = choice.copy(effort = a.levelOf(sessionId, info.started_at)); if (!p.levelPicked) p.takenLevel = choice.effort; if (guessed && choiceKnown) carryChoice() }
        if (choiceKnown) { if (p.waiting.isEmpty()) takeRecorded() else share(); return }
        choiceKnown = true
        recorded?.let { choice = choiceOf(it).copy(effort = choice.effort) }
        if (picked || unanswered) carryChoice() // the effort, picked before that; what was queued with a pick that may have been refused
        share(); answered()
    }
    /** The model the agent has the chat on, by its record or by what it has taken since. */
    private var recorded: String? = null
    /**
     * That can be another one than this screen was opened with (an older row of the list; changed elsewhere). It is the chat's, unless
     * something was picked here, or words wait in the queue with theirs, or were sent: the record can be from before that, or name the
     * model Hermes fell back on.
     */
    private fun takeRecorded() {
        val model = recorded
        if (model == null || picked || restored || sends > 0 || choice.model?.let { sameModel(it, model) } == true) return
        if (trackers(graph.runs.trackers.value).any { it.state.value.queued != null }) return
        choice = choiceOf(model).copy(effort = choice.effort); choiceKnown = true
    }
    /** Opened again after the phone closed the app: it goes on with the model that was picked in it. */
    private val restored = chosen != null && chosenPicked
    /** The chat's own model, or (null) the agent's last-used one. The provider the agent took it with counts, also before that is saved. */
    private fun choiceOf(model: String?): ModelChoice = (agent?.choiceOf(sessionId, model, session?.started_at) ?: ModelChoice(model, null, null)).let { c ->
        shared.has?.takeIf { model != null && it.model == c.model && it.provider != null && it.provider != c.provider }?.let { c.copy(provider = it.provider, fast = false) } ?: c
    }

    /** [choice] as it is sent. */
    internal fun sendChoice(): ModelChoice = ModelCatalog.sendable(graph.models.options.value[agentId], choice)

    /** The same as far as it is known: before the chat's own model is, only the effort. */
    private fun knownChoice() = if (choiceKnown) sendChoice() else ModelChoice(null, null, choice.effort)

    /** The model, effort or Fast was picked in this chat, on this screen (also before the phone closed the app under a new chat): that is what goes. */
    var picked = chosen != null && chosenPicked && session == null
        private set
    /**
     * A task of this chat came on screen. What is queued behind it goes out with its own model and effort, so the chat shows those
     * (not the agent's last ones, which may be another chat's), unless the owner has picked here already. A chat known only by its
     * id takes its task's. What was last chosen in the chat ([lastChosen]) is newer than what a task was sent with, unless the
     * task has only just [learned] it from the agent.
     */
    private fun choiceFrom(t: RunTracker, learned: Boolean = false) {
        val s = t.state.value
        val chat = session ?: return run { if (!picked && s.sendFailed) { choice = t.choice; levelFixed = true } } // a new chat's choice is its own; a first message that failed is shown there with what it goes with
        if (s.synced || s.agentId != agentId) return
        if ((picked || shared.waiting.isNotEmpty()) && choiceKnown) return queueFor(t)
        if (unanswered && !choiceKnown && !learned) return queueFor(t) // it can have the model that was refused
        val waits = graph.runs.queuedChoice(t)
        if (!learned && waits?.model == null && (waits != null || t.asksModel && t.localId !in shared.older)) { // the agent is asked for its model: this screen goes by the agent too, not by the row or what was picked last
            if (!choiceKnown || !recordIn && !restored) { unanswered = true; choiceKnown = false; if (waits != null && !picked && !levelGuessed) choice = choice.copy(effort = waits.effort) }
            return queueFor(t)
        }
        if (t.asksModel) return // it doesn't know either, yet
        val c = (waits ?: t.choice.takeIf { s.queued != null || !choiceKnown }?.let { c -> agent?.levels?.get(chat.id)?.let { c.copy(effort = it.ifEmpty { null }) } ?: c }) // picked since that task was sent
            ?.let { c -> lastChosen?.takeIf { !learned }?.copy(effort = c.effort) ?: c }?.let { c -> if (levelGuessed) c.copy(effort = choice.effort) else c } ?: return
        if (!levelGuessed) { levelKnown = true; levelFixed = true }
        choice = if (picked) c.copy(effort = choice.effort) else if (c.model == null && choiceKnown) choice.copy(effort = c.effort) else c
        if (c.model != null) choiceKnown = true // newer than the agent's record of the chat, and with its provider
        if ((picked || unanswered) && choiceKnown) carryChoice()
    }

    /** Messages that ask the agent for the chat's model, sent while it wasn't known here and with nothing picked since. */
    private val asking = mutableSetOf<String>()
    /** One of those goes with [c]. A record of the chat asked for before that is older, whether it is in or not: the chat shows what it goes with. */
    private fun wentWith(c: ModelChoice) { if (c.model == null) return; agentHas(shared, c); if (!sendChoice().sameModel(c)) { choice = c.copy(effort = choice.effort); carryChoice() } }

    /** What is queued in this chat goes out with what the chat shows, also when that is picked afterwards, and by whichever screen it was queued. */
    private fun carryChoice() = (trackers(graph.runs.trackers.value) + graph.runs.forChat(agentId, sessionId)).distinct().filter { !it.state.value.synced }.forEach { queueFor(it) }
    /** While the agent hasn't answered a pick, what is saved with it doesn't name that: should the phone close the app, the agent is asked first, as for a chat whose model isn't known. */
    private fun queueFor(t: RunTracker) = shared.let { p -> graph.runs.queueChoice(t, knownChoice(), if (p.waiting.isEmpty()) knownChoice() else ModelChoice(null, null, p.takenLevel)) }

    /** The picks of this chat, which its other screens share; a new chat has none yet. */
    private val shared: ChatPicks get() = sessionId?.let { graph.picksOf(agentId, it) } ?: unshared
    private val unshared = ChatPicks()
    /** Some were made here and aren't settled; and whether anything had been [picked] here before them, or the agent took one. */
    private var asks = false
    private var pickedBefore = false
    /** Goes on with its model if the phone closes the app: picked here, before it closed it the last time too, or on another screen just now. */
    val keepsModel: Boolean get() = picked || restored || shared.waiting.isNotEmpty()
    /** The agent hasn't answered a pick, or it isn't known yet what it made of the last one: then no model is put away with the chat. */
    val waitsForAgent: Boolean get() = shared.waiting.isNotEmpty() || unanswered && !choiceKnown

    /** While the agent hasn't answered a pick, every screen of the chat shows the same. */
    private fun share() { val p = shared; if (p.waiting.isEmpty()) return; p.now = choice.takeIf { choiceKnown }; asking.clear(); otherScreens().onEach { it.asking.clear() }.forEach { o -> p.now?.let { o.choice = it; o.choiceKnown = true } ?: o.ownAgain() } }
    /** All refused, and the chat's own model wasn't known when the first was picked: what this screen knows of it, or nothing until the agent's record is in. */
    private fun ownAgain() {
        val p = shared; val own = recorded ?: if (recordIn) chatInfo?.model else session?.model?.takeIf { !unanswered }
        choice = (if (own != null) choiceOf(own) else p.taken.copy(fast = false)).copy(effort = p.takenLevel); choiceKnown = own != null || recordIn
    }
    /** None of those made here waits any more. If the agent took none of them, nothing is picked here: its record of the chat counts again. */
    private fun answered() { if (asks && choiceKnown && shared.waiting.none { it.by === this }) { asks = false; picked = pickedBefore } }
    /** The agent has the chat on [c] now. */
    private fun agentTook(p: ChatPicks, c: ModelChoice) { sessionId?.let { graph.runs.forChat(agentId, it) }?.forEach { if (it.asksModel) p.older += it.localId }; agentHas(p, c) }
    private fun agentHas(p: ChatPicks, c: ModelChoice) { p.has = c; p.times++; (otherScreens() + this).forEach { it.recorded = c.model } }

    /** WRITE-4: a model with its thinking level, as one pick: the level goes back too if the agent refuses the model. */
    fun pickRecent(c: ModelChoice) {
        val name = c.model ?: return; val p = shared
        if (!choiceKnown || !choice.sameModel(c)) return pickModel(name, c.provider, withLevel = true, level = c.effort)
        if (choice.effort == c.effort) return
        val before = p.takenLevel; pickEffort(c.effort)
        p.waiting.lastOrNull()?.let { it.withLevel = true; it.level = c.effort; p.takenLevel = before; carryChoice(); keepLevel() } // saved: the level of before
    }

    /** [withLevel]: and with [level]; else the chat keeps the one it has. [fast]: and with Fast, which was turned on for it. */
    fun pickModel(model: String, provider: String?, withLevel: Boolean = false, level: String? = null, fast: Boolean = false) {
        val p = shared
        if (p.waiting.isEmpty()) { p.taken = choice; p.takenKnown = choiceKnown; p.takenLevel = choice.effort; p.levelPicked = false }
        else { p.waiting.last().fast = choice.fast; if (p.taken.sameModel(choice)) p.taken = p.taken.copy(fast = choice.fast) } // to go back to as it was left
        if (!asks) pickedBefore = picked
        picked = true; if (withLevel) { levelKnown = true; p.levelPicked = true }
        choice = choice.at(model, provider).let { if (withLevel) it.copy(effort = level) else it }.let { if (fast) it.copy(fast = true) else it }; choiceKnown = true
        // The same one as before, picked again: whatever is refused now, Fast stays as the switch shows it.
        if (p.taken.sameModel(choice)) p.taken = p.taken.copy(fast = choice.fast)
        p.waiting.forEach { if (it.model == model && it.provider == provider) it.fast = choice.fast }
        choosing()
        val client = if (sessionId == null) null else graph.client(agentId)
        if (client == null) { carryChoice(); return keepChoice() }
        // A level picked with the one before it is this one's too, and what the chat has if a later one is refused.
        val levelToo = withLevel || p.waiting.lastOrNull()?.withLevel == true
        asks = true; p.waiting += Pick(this, client, model, provider, levelToo, choice.effort.takeIf { levelToo }); share(); carryChoice(); keepChoice()
        askNext()
    }

    /** As its turn comes: the newest pick, or if there is none, the level and Fast unless the agent has them. In the app's scope: picked just before Back, it still has to reach the agent, and a refusal is still said. */
    private fun askNext() { val p = shared; val sid = sessionId ?: return; graph.scope.launch { p.asking.withLock { p.waiting.lastOrNull()?.let { it.by.ask(p, sid, it) } ?: askLevel(p, sid) } } }

    private suspend fun ask(p: ChatPicks, sid: String, pick: Pick) {
        try {
            p.now?.let { choice = it } // the level or Fast, picked on another screen of the chat since
            val levels = p.levels
            pick.client.lockModel(sid, pick.model, pick.provider, sendChoice().options())
            p.now?.let { choice = it }
            val shows = p.waiting.last() === pick // else another one was picked meanwhile: that one shows, and goes next
            p.taken = if (shows) choice else ModelChoice(pick.model, pick.provider, null, pick.fast); p.takenKnown = true
            if (shows) p.takenLevel = choice.effort else if (pick.withLevel) p.takenLevel = pick.level
            while (p.waiting.first() !== pick) p.waiting.removeAt(0) // older ones that never went
            pickedBefore = true; p.levelsTaken = levels
            agentTook(p, p.taken)
            session = session?.copy(model = pick.model)
            onModel(agentId, sid, pick.model)
            val level = choice.takeIf { shows && levelKnown }
            try { graph.store.updateAgent(agentId) { it.copy(lastModel = pick.model, lastProvider = pick.provider).let { a -> if (level == null) a else a.withLevel(sid, level.effort) } } } catch (_: java.io.IOException) { } // a full phone: only not remembered for next time
        } catch (e: ApiException) {
            if (p.waiting.last() !== pick) return
            p.now?.let { choice = it }
            if (e.kind == ApiException.Kind.Network) while (p.waiting.first() !== pick) p.waiting.removeAt(0) // no answer: nor would the older ones get one, each after its own wait
            val before = p.waiting.getOrNull(p.waiting.size - 2)
            if (before != null) choice = ModelChoice(before.model, before.provider, if (before.withLevel) before.level else p.takenLevel, before.fast) // picked before it, and goes next
            else if (p.takenKnown) choice = p.taken.copy(effort = p.takenLevel, fast = if (p.taken.sameModel(choice)) choice.fast else p.taken.fast) // the same one: Fast is as the switch shows it
            else ownAgain()
            share(); carryChoice()
            agent?.let { errors.show(toaster, it, e) }
        } finally {
            p.waiting.remove(pick)
            p.now?.let { choice = it }; carryChoice() // also when its screen was left; what is queued is saved with it now
            val all = otherScreens() + this; all.forEach { it.answered() }
            // Until now the agent's record of the chat had to wait. After a refusal it can still say another model than the chat was opened with.
            if (p.waiting.isEmpty()) { p.now = null; keepChoice(); all.forEach { it.takeRecorded() } }
        }
    }

    /** With the model the chat shows by then. */
    private suspend fun askLevel(p: ChatPicks, sid: String) {
        if (p.chooser !== chooser || p.levelsTaken == p.levels || !choiceKnown) return
        val c = sendChoice(); val levels = p.levels; val model = c.model ?: return
        runCatching { graph.client(agentId)?.let { it.lockModel(sid, model, c.provider, c.options()); p.levelsTaken = levels; agentTook(p, c) } }
    }

    fun pickEffort(effort: String?) {
        picked = true; pickedBefore = true
        choice = choice.copy(effort = effort); levelKnown = true
        shared.let { p -> p.takenLevel = effort; p.levelPicked = true; p.waiting.forEach { it.withLevel = false } } // newer than those of the picks
        carryChoice(); keepLevel(); share()
        lockChoice()
    }

    /** #159: Fast, for the model and provider the chat has now and only them, once they are known. Off needs nothing from the agent's list. */
    fun pickFast(on: Boolean) {
        if (!choiceKnown) return
        val now = sendChoice()
        if (on && ModelCatalog.fast(graph.models.options.value[agentId], now.model, now.provider) != true) return
        picked = true; pickedBefore = true
        choice = if (on) now.copy(fast = true) else choice.copy(fast = false)
        carryChoice(); keepChoice(); share()
        lockChoice()
    }

    /**
     * What the owner last chose in this chat, once Fast has been on in it: model, provider and Fast. It is saved at every pick,
     * refusal and send ([keepChoice]), so a task, a queue or another screen never knows better.
     */
    private val lastChosen: ModelChoice? get() = agent?.fastChats?.get(sessionId)
    /** The id a new chat will have, from its first send on. */
    private var planned: String? = null
    /** [lastChosen] is what the chat shows now, also when its screen goes at once. Read as it is written, so the last one stays. A level picked with a model is saved once the agent has answered that: until then the one the chat had is. */
    private fun keepChoice() {
        val sid = sessionId ?: planned ?: return; val a = agentId; if (levelKnown) levelFixed = true else levelGuessed = true
        val p = shared
        graph.scope.launch { try { graph.store.updateAgent(a) { c -> c.withChosen(sid, choice.takeIf { choiceKnown }).let { if (levelKnown && p.waiting.isEmpty()) it.withLevel(sid, choice.effort) else it } } } catch (_: java.io.IOException) { } }
    }
    /** The level alone: known before the chat's model is. */
    private fun keepLevel() {
        if (!levelKnown) { levelGuessed = true; return }
        levelFixed = true
        val sid = sessionId ?: planned ?: return; val a = agentId; val p = shared
        graph.scope.launch { try { graph.store.updateAgent(a) { it.withLevel(sid, if (p.waiting.isEmpty()) choice.effort else p.takenLevel) } } catch (_: java.io.IOException) { } }
    }

    /** This screen, for [ChatPicks.chooser]. */
    private val chooser = Any()
    private fun choosing() { shared.chooser = chooser }
    /** The level or Fast was picked: the agent hears of it with the chat's model, once that is known: it would put the chat on another one's. */
    private fun lockChoice() {
        if (sessionId == null || choice.model == null || !choiceKnown) return
        asking.clear(); shared.levels++; choosing(); askNext()
    }

    fun updateSession(s: SessionDto) { titleLooks.edited(); session = s.keepingPreview(session) }
    private val titleLooks = TitleLooks()

    /**
     * The chat's title as Hermes has it now: one it gave a new chat, a rename or a title cleared somewhere else. Whether this
     * look may set it is [TitleLooks]'s to say (the newest look, and none from before an edit here).
     */
    private fun learnTitle(info: SessionDto, look: TitleLooks.Look) {
        val s = session
        if (s != null && info.id != s.id) return
        if (!titleLooks.mayTake(look)) return
        session = if (s == null) info else if (info.title != s.title) s.copy(title = info.title) else s
    }

    /** The first words of this chat, for "Use my first message as the title": Hermes's listing, else its first row when all of it is loaded. */
    fun firstWords(): String? = session?.rawPreview?.takeIf { it.isNotBlank() && !app.talaria.history.JobWords.instructed(it) } ?: if (hasOlder) null else Transcript.turns(history).firstOrNull { !it.machine && it.userText != null }?.userText

    fun close() {
        graph.runs.hide(this) // only this screen's own mark
        otherScreens().forEach { it.settleKept() } // a copy that stayed for this one
        // Finished runs nobody merged (screen left early) are released; live ones keep running. Another screen
        // that shows the same chat holds on to them itself.
        // Failed sends stay (with "Tap to retry") until retried or discarded.
        trackers(graph.runs.trackers.value).filter { it.state.value.synced }.forEach { graph.runs.release(it) }
        held.clear()
    }

    // Last: opening may already show and merge tasks, which needs everything above.
    init {
        scope.launch { graph.sessionEdits.collect { (a, s) -> if (a == agentId && s.id == sessionId) updateSession(s) } }
        // Fast turned off, or a pick refused, after [chosen] was put away: the record knows. One for another model is older: it was changed elsewhere since.
        // So with the level: what was picked on another screen of the chat since is what it has.
        choice = chosen?.let { c -> (lastChosen?.takeIf { it.model == c.model || it.model == session?.model } ?: c).copy(effort = agent?.levels?.get(session?.id).let { if (it == null) c.effort else it.ifEmpty { null } }) } ?: choiceOf(session?.model?.takeIf { !unanswered })
        // Answered while the app still ran (only its screen was built again): that is known.
        if (unanswered) shared.taken.takeIf { shared.waiting.isEmpty() && shared.takenKnown && it.model != null }?.let { t -> choice = (lastChosen?.takeIf { it.sameModel(t) } ?: t).copy(effort = choice.effort); choiceKnown = true }
        agent?.takeIf { it.lastEffort != null && it.levelsFromMs == null }?.let { a ->
            graph.scope.launch { try { graph.store.updateAgent(a.id) { it.copy(levelsFromMs = it.levelsFromMs ?: System.currentTimeMillis()) } } catch (_: java.io.IOException) { } }
        }
        shared.now?.let { choice = it; choiceKnown = true } // picked on a screen of this chat that was left since, or lies under this one: the agent hasn't answered yet
        if (session == null && !prefilled) adoptLeftover()
        // A first message that couldn't be sent has no chat yet: this is where it can be seen, tried again or taken back.
        if (session == null && !prefilled) graph.runs.trackers.value.filter { noChatYet(it) }.forEach { take(it) }
        session?.let { open(it) }
        scope.launch { graph.runs.states.collect { onRunStates() } }
        scope.launch { graph.drafts.loaded(); lookAtPrompts() }
        // Again at once if the agent gets another address while the chat is open: what the bar and the picker say is from its list.
        scope.launch { graph.agents.map { l -> l.firstOrNull { it.id == this@ChatModel.agentId }?.baseUrl }.distinctUntilChanged().collect { graph.models.load(this@ChatModel.agentId) } }
    }

    companion object {
        /** One model, whichever provider is written in front of it (or none): the same one "Answered by" would name. */
        fun sameModel(a: String, b: String) = a.substringAfterLast('/') == b.substringAfterLast('/')
        const val PAGE = 30
        const val TRANSCRIPT_WINDOW = 100
        const val MAX_RECOVERY_PAGES = 10
        private val READ_AGAIN_MS = listOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L)
        /** #108: what "Continue from here" puts in the box. The agent checks its own work first: a step may have half happened. */
        const val ATTACHED_WAITS = "What you attached can be sent when the task has finished. Take it off to add only your words, or to have them sent when it's done."
        const val ATTACHED_AFTER_RESTART = "Tap Continue from here first. Then what you attached can be sent."
        /** CMP-1. */
        const val ASK_AGAIN = "A command you asked me to approve timed out while I was away. If it's still needed, ask me again now."
        private const val RESTART_ENDS_MS = 15_000L
        const val ALREADY_SENT = "It had already been sent."
        const val KEPT_BELOW = "Not sent, kept below: the task didn't succeed."
        /** One message waits for its Undo at a time: the box's, or a card's button. */
        const val ONE_WAITS = "A message is about to go. Undo it first."
        const val CARD_GONE = "Nothing was sent: the chat has moved on."
        const val CARD_UNSEEN = "Not sent: Undo was out of sight."
        const val GOES_ONCE_CLOSED = "Your message goes once the last task is closed. To attach something now, empty the box."
        /** The app has given up on closing the task it waits for. */
        const val NOT_GONE = "Your message hasn't gone yet. Tap Send again, or empty the box."
        const val SENDS_ONCE_CLOSED = "Sends once the last task is closed. Keep this chat open."
        const val CONTINUE = "Please continue from where you stopped. First check what you already completed, then finish the rest of the task."
    }
}
