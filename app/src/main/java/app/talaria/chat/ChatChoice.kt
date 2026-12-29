package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.run.ModelChoice
import app.talaria.run.RunTracker
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * What a chat's next message goes with: model, provider, thinking level and Fast. What the owner picks shows at once, the agent is asked to
 * put the chat on it, and a refusal puts back what the chat had. The picks themselves are in [ChatPicks], which the chat's screens share.
 */
class ChatChoice(
    private val graph: AppGraph,
    private val chat: WhichChat,
    private val say: Messages,
    /** How an agent's errors are worded and said. */
    private val errors: ErrorWords,
    /** The tasks this screen shows. */
    private val tasks: () -> List<RunTracker>,
    /** The same of the chat's other screens. */
    private val others: () -> List<ChatChoice>,
    /** Something was sent from this screen. */
    private val sentHere: () -> Boolean,
    /** Told when the agent took a model picked here. */
    private val onModel: (agentId: String, sessionId: String, model: String) -> Unit,
    /** The model it went to before the phone closed the app, and whether the owner had picked that in it ([picked]). */
    chosen: ModelChoice?, chosenPicked: Boolean,
    /** The agent hadn't answered a pick by then. Whether it took it only its record says: until that is in, the chat's model isn't known, as with one opened by its id. */
    unanswered: Boolean,
) {
    private val agentId: String get() = chat.agentId
    private val sessionId: String? get() = chat.sessionId
    private val agent: AgentConfig? get() = chat.agent

    var choice by mutableStateOf(ModelChoice(null, null, null))
        private set
    /** False: opened by its id alone, so [choice] is only the agent's last-used one, until the agent's record of the chat is in. */
    var choiceKnown by mutableStateOf(chat.session == null || !unanswered && (chosen != null || chat.session?.model != null))
        private set
    /** The model, effort or Fast was picked in this chat, on this screen (also before the phone closed the app under a new chat): that is what goes. */
    var picked = chosen != null && chosenPicked && chat.session == null
        private set
    /** So it is on a screen where a message, or words that are queued, ask the agent for the chat's model themselves: the row it was opened from can be older. */
    private var unanswered = unanswered
    /** Opened again after the phone closed the app: it goes on with the model that was picked in it. */
    private val restored = chosen != null && chosenPicked

    /** WRITE-3: the level shown was picked, sent or queued in this chat. Not yet: the agent's record of the chat, which says since when it is there, may change it. */
    private var levelFixed = false
    /** Its record is in, or the level was picked. Before that, a chat begun elsewhere shows and sends the level of before the update: never saved as the chat's own. */
    private var levelKnown = chat.session == null || chat.session?.started_at != null
    /** Something was sent here before that: what its task went with says nothing about the chat's own level. */
    private var levelGuessed = false
    /** The model the agent has the chat on, by its record or by what it has taken since. */
    private var recorded: String? = null
    /** The id a new chat will have, from its first send on. */
    var planned: String? = null
    /** Messages that ask the agent for the chat's model, sent while it wasn't known here and with nothing picked since. */
    private val asking = mutableSetOf<String>()

    /** The picks of this chat, which its other screens share; a new chat has none yet. */
    private val shared: ChatPicks get() = sessionId?.let { graph.picksOf(agentId, it) } ?: unshared
    private val unshared = ChatPicks()
    /** This screen, for [ChatPicks.chooser]. */
    private val chooser = Any()
    /** Some were made here and aren't settled; and whether anything had been [picked] here before them, or the agent took one. */
    private var asks = false
    private var pickedBefore = false
    /**
     * What the owner last chose in this chat, once Fast has been on in it: model, provider and Fast. It is saved at every pick,
     * refusal and send ([keepChoice]), so a task, a queue or another screen never knows better.
     */
    private val lastChosen: ModelChoice? get() = agent?.fastChats?.get(sessionId)

    /** Goes on with its model if the phone closes the app: picked here, before it closed it the last time too, or on another screen just now. */
    val keepsModel: Boolean get() = picked || restored || shared.waiting.isNotEmpty()
    /** The agent hasn't answered a pick, or it isn't known yet what it made of the last one: then no model is put away with the chat. */
    val waitsForAgent: Boolean get() = shared.waiting.isNotEmpty() || unanswered && !choiceKnown

    /** [choice] as it is sent. */
    fun sendChoice(): ModelChoice = ModelCatalog.sendable(graph.models.options.value[agentId], choice)
    /** The same as far as it is known: before the chat's own model is, only the effort. */
    fun knownChoice() = if (choiceKnown) sendChoice() else ModelChoice(null, null, choice.effort)

    /** The chat's own model, or (null) the agent's last-used one. The provider the agent took it with counts, also before that is saved. */
    private fun choiceOf(model: String?): ModelChoice {
        val c = agent?.choiceOf(sessionId, model, chat.session?.started_at) ?: ModelChoice(model, null, null)
        val took = shared.has?.takeIf { model != null && it.model == c.model && it.provider != null && it.provider != c.provider } ?: return c
        return c.copy(provider = took.provider, fast = false)
    }

    // ------------------------------------------------------------ what the agent's record of the chat says

    /** For [learn]: how often the agent had taken a pick from this phone when its record was asked for. */
    val timesTaken: Int get() = shared.times

    /** The agent's record of the chat, [asked] for when it had taken that many picks from this phone ([ChatPicks.times]): one taken since is newer. */
    fun learn(info: SessionDto?, asked: Int) {
        if (info == null) return
        val p = shared
        recorded = if (asked == p.times) info.model else p.has?.model
        val guessed = !levelKnown
        levelKnown = true
        // While a pick with its level waits, the phone has the level of before saved ([keepChoice]).
        if (!levelFixed && !(p.levelPicked && p.waiting.isNotEmpty())) agent?.let { a ->
            choice = choice.copy(effort = a.levelOf(sessionId, info.started_at))
            if (!p.levelPicked) p.takenLevel = choice.effort
            if (guessed && choiceKnown) carryChoice()
        }
        if (choiceKnown) {
            if (p.waiting.isEmpty()) takeRecorded() else share()
            return
        }
        choiceKnown = true
        recorded?.let { choice = choiceOf(it).copy(effort = choice.effort) }
        if (picked || unanswered) carryChoice() // the effort, picked before that; what was queued with a pick that may have been refused
        share()
        answered()
    }

    /**
     * That can be another one than this screen was opened with (an older row of the list; changed elsewhere). It is the chat's, unless
     * something was picked here, or words wait in the queue with theirs, or were sent: the record can be from before that, or name the
     * model Hermes fell back on.
     */
    private fun takeRecorded() {
        val model = recorded
        if (model == null || picked || restored || sentHere() || choice.model?.let { ChatModel.sameModel(it, model) } == true) return
        if (tasks().any { it.state.value.queued != null }) return
        choice = choiceOf(model).copy(effort = choice.effort)
        choiceKnown = true
    }

    // ------------------------------------------------------------ what the chat's tasks go with

    /** [t] came on screen. */
    fun taskHere(t: RunTracker) {
        choiceFrom(t)
        if (t.asksModel && !choiceKnown && t.localId !in shared.older) asking += t.localId
    }

    /** #204: the agent may have told [t] the chat's own model by now. */
    fun toldBy(t: RunTracker) {
        if (!choiceKnown && t.toldModel && t.localId !in shared.older) choiceFrom(t, learned = true)
        if (t.toldModel && asking.remove(t.localId)) wentWith(t.choice)
    }

    /** The task [id] goes out asking the agent for the chat's model. */
    fun asksFor(id: String) { asking += id }

    /**
     * A task of this chat came on screen. What is queued behind it goes out with its own model and effort, so the chat shows those
     * (not the agent's last ones, which may be another chat's), unless the owner has picked here already. A chat known only by its
     * id takes its task's. What was last chosen in the chat ([lastChosen]) is newer than what a task was sent with, unless the
     * task has only just [learned] it from the agent.
     */
    private fun choiceFrom(t: RunTracker, learned: Boolean = false) {
        val s = t.state.value
        val session = chat.session
        if (session == null) { // a new chat's choice is its own; a first message that failed is shown there with what it goes with
            if (!picked && s.sendFailed) { choice = t.choice; levelFixed = true }
            return
        }
        if (s.synced || s.agentId != agentId) return
        if ((picked || shared.waiting.isNotEmpty()) && choiceKnown) return queueFor(t)
        if (unanswered && !choiceKnown && !learned) return queueFor(t) // it can have the model that was refused
        val waits = graph.runs.queuedChoice(t)
        // The agent is asked for its model: this screen goes by the agent too, not by the row or what was picked last.
        if (!learned && waits?.model == null && (waits != null || t.asksModel && t.localId !in shared.older)) {
            if (!choiceKnown || !chat.recordIn && !restored) {
                unanswered = true
                choiceKnown = false
                if (waits != null && !picked && !levelGuessed) choice = choice.copy(effort = waits.effort)
            }
            return queueFor(t)
        }
        if (t.asksModel) return // it doesn't know either, yet
        val c = (waits ?: t.choice.takeIf { s.queued != null || !choiceKnown }
            ?.let { c -> agent?.levels?.get(session.id)?.let { c.copy(effort = it.ifEmpty { null }) } ?: c }) // picked since that task was sent
            ?.let { c -> lastChosen?.takeIf { !learned }?.copy(effort = c.effort) ?: c }
            ?.let { c -> if (levelGuessed) c.copy(effort = choice.effort) else c } ?: return
        if (!levelGuessed) { levelKnown = true; levelFixed = true }
        choice = if (picked) c.copy(effort = choice.effort) else if (c.model == null && choiceKnown) choice.copy(effort = c.effort) else c
        if (c.model != null) choiceKnown = true // newer than the agent's record of the chat, and with its provider
        if ((picked || unanswered) && choiceKnown) carryChoice()
    }

    /** One of those goes with [c]. A record of the chat asked for before that is older, whether it is in or not: the chat shows what it goes with. */
    private fun wentWith(c: ModelChoice) {
        if (c.model == null) return
        agentHas(shared, c)
        if (!sendChoice().sameModel(c)) { choice = c.copy(effort = choice.effort); carryChoice() }
    }

    /** What is queued in this chat goes out with what the chat shows, also when that is picked afterwards, and by whichever screen it was queued. */
    private fun carryChoice() = (tasks() + graph.runs.forChat(agentId, sessionId)).distinct().filter { !it.state.value.synced }.forEach { queueFor(it) }
    /** While the agent hasn't answered a pick, what is saved with it doesn't name that: should the phone close the app, the agent is asked first, as for a chat whose model isn't known. */
    fun queueFor(t: RunTracker) {
        val p = shared
        graph.runs.queueChoice(t, knownChoice(), if (p.waiting.isEmpty()) knownChoice() else ModelChoice(null, null, p.takenLevel))
    }

    /** [t], which couldn't be sent, goes again: with what the chat shows, unless it may have arrived: then exactly as it was (docs/SENDING.md, rule 2). */
    fun retry(t: RunTracker) {
        val new = sessionId == null
        // One that failed in another new chat goes as it was written, and the bar shows that, unless something was picked here; its chat has that from now on.
        if (new && !picked) choice = t.choice
        val unsure = unanswered && !choiceKnown // it can name the pick that was refused: it asks for the chat's model again
        if (unsure && !t.posted) asking += t.localId
        val now = if (new && !picked) null else if (choiceKnown) sendChoice() else knownChoice().takeIf { picked || unsure }
        graph.runs.retry(t, now, asks = unsure)
        if (new) { planned = t.state.value.plannedSessionId; keepChoice() }
    }

    // ------------------------------------------------------------ a new chat

    /** The new chat is with another agent now. */
    fun anotherAgent() {
        planned = null
        choice = agent?.choiceOf(null, null) ?: ModelChoice(null, null, null)
        picked = false
        levelFixed = false
        levelKnown = true
    }

    /** The new chat's first message went with [sent], and the agent has the chat on that. Returns what was picked since, if that is another model: a pick like any other, now that there is a chat to ask it for. */
    fun startedWith(sent: ModelChoice): ModelChoice? {
        val since = choice.takeIf { picked && it.model != null && !sendChoice().sameModel(ModelCatalog.sendable(graph.models.options.value[agentId], sent)) }
        if (since != null) choice = sent
        return since
    }

    // ------------------------------------------------------------ picking

    /** While the agent hasn't answered a pick, every screen of the chat shows the same. */
    private fun share() {
        val p = shared
        if (p.waiting.isEmpty()) return
        p.now = choice.takeIf { choiceKnown }
        asking.clear()
        others().onEach { it.asking.clear() }.forEach { o ->
            val now = p.now
            if (now != null) { o.choice = now; o.choiceKnown = true } else o.ownAgain()
        }
    }
    /** All refused, and the chat's own model wasn't known when the first was picked: what this screen knows of it, or nothing until the agent's record is in. */
    private fun ownAgain() {
        val p = shared
        val own = recorded ?: if (chat.recordIn) chat.info?.model else chat.session?.model?.takeIf { !unanswered }
        choice = (if (own != null) choiceOf(own) else p.taken.copy(fast = false)).copy(effort = p.takenLevel)
        choiceKnown = own != null || chat.recordIn
    }
    /** None of those made here waits any more. If the agent took none of them, nothing is picked here: its record of the chat counts again. */
    private fun answered() { if (asks && choiceKnown && shared.waiting.none { it.by === this }) { asks = false; picked = pickedBefore } }
    /** The agent has the chat on [c] now. */
    private fun agentTook(p: ChatPicks, c: ModelChoice) {
        sessionId?.let { graph.runs.forChat(agentId, it) }?.forEach { if (it.asksModel) p.older += it.localId }
        agentHas(p, c)
    }
    private fun agentHas(p: ChatPicks, c: ModelChoice) { p.has = c; p.times++; (others() + this).forEach { it.recorded = c.model } }

    /** WRITE-4: a model with its thinking level, as one pick: the level goes back too if the agent refuses the model. */
    fun pickRecent(c: ModelChoice) {
        val name = c.model ?: return
        val p = shared
        if (!choiceKnown || !choice.sameModel(c)) return pickModel(name, c.provider, withLevel = true, level = c.effort)
        if (choice.effort == c.effort) return
        val before = p.takenLevel
        pickEffort(c.effort)
        p.waiting.lastOrNull()?.let { it.withLevel = true; it.level = c.effort; p.takenLevel = before; carryChoice(); keepLevel() } // saved: the level of before
    }

    /** [withLevel]: and with [level]; else the chat keeps the one it has. [fast]: and with Fast, which was turned on for it. */
    fun pickModel(model: String, provider: String?, withLevel: Boolean = false, level: String? = null, fast: Boolean = false) {
        val p = shared
        if (p.waiting.isEmpty()) {
            p.taken = choice; p.takenKnown = choiceKnown; p.takenLevel = choice.effort; p.levelPicked = false
        } else { // to go back to as it was left
            p.waiting.last().fast = choice.fast
            if (p.taken.sameModel(choice)) p.taken = p.taken.copy(fast = choice.fast)
        }
        if (!asks) pickedBefore = picked
        picked = true
        if (withLevel) { levelKnown = true; p.levelPicked = true }
        choice = choice.at(model, provider).let { if (withLevel) it.copy(effort = level) else it }.let { if (fast) it.copy(fast = true) else it }
        choiceKnown = true
        // The same one as before, picked again: whatever is refused now, Fast stays as the switch shows it.
        if (p.taken.sameModel(choice)) p.taken = p.taken.copy(fast = choice.fast)
        p.waiting.forEach { if (it.model == model && it.provider == provider) it.fast = choice.fast }
        choosing()
        val client = if (sessionId == null) null else graph.client(agentId)
        if (client == null) { carryChoice(); return keepChoice() }
        // A level picked with the one before it is this one's too, and what the chat has if a later one is refused.
        val levelToo = withLevel || p.waiting.lastOrNull()?.withLevel == true
        asks = true
        p.waiting += Pick(this, client, model, provider, levelToo, choice.effort.takeIf { levelToo })
        share(); carryChoice(); keepChoice()
        askNext()
    }

    /** As its turn comes: the newest pick, or if there is none, the level and Fast unless the agent has them. In the app's scope: picked just before Back, it still has to reach the agent, and a refusal is still said. */
    private fun askNext() {
        val p = shared
        val sid = sessionId ?: return
        graph.scope.launch { p.asking.withLock { p.waiting.lastOrNull()?.let { it.by.ask(p, sid, it) } ?: askLevel(p, sid) } }
    }

    private suspend fun ask(p: ChatPicks, sid: String, pick: Pick) {
        try {
            p.now?.let { choice = it } // the level or Fast, picked on another screen of the chat since
            val levels = p.levels
            pick.client.lockModel(sid, pick.model, pick.provider, sendChoice().options())
            p.now?.let { choice = it }
            val shows = p.waiting.last() === pick // else another one was picked meanwhile: that one shows, and goes next
            p.taken = if (shows) choice else ModelChoice(pick.model, pick.provider, null, pick.fast)
            p.takenKnown = true
            if (shows) p.takenLevel = choice.effort else if (pick.withLevel) p.takenLevel = pick.level
            while (p.waiting.first() !== pick) p.waiting.removeAt(0) // older ones that never went
            pickedBefore = true
            p.levelsTaken = levels
            agentTook(p, p.taken)
            chat.session = chat.session?.copy(model = pick.model)
            onModel(agentId, sid, pick.model)
            val level = choice.takeIf { shows && levelKnown }
            try {
                graph.store.updateAgent(agentId) {
                    it.copy(lastModel = pick.model, lastProvider = pick.provider).let { a -> if (level == null) a else a.withLevel(sid, level.effort) }
                }
            } catch (_: IOException) { } // a full phone: only not remembered for next time
        } catch (e: ApiException) {
            if (p.waiting.last() !== pick) return
            p.now?.let { choice = it }
            if (e.kind == ApiException.Kind.Network) while (p.waiting.first() !== pick) p.waiting.removeAt(0) // no answer: nor would the older ones get one, each after its own wait
            val before = p.waiting.getOrNull(p.waiting.size - 2)
            if (before != null) choice = ModelChoice(before.model, before.provider, if (before.withLevel) before.level else p.takenLevel, before.fast) // picked before it, and goes next
            else if (p.takenKnown) choice = p.taken.copy(effort = p.takenLevel, fast = if (p.taken.sameModel(choice)) choice.fast else p.taken.fast) // the same one: Fast is as the switch shows it
            else ownAgain()
            share(); carryChoice()
            agent?.let { errors.show(say, it, e) }
        } finally {
            p.waiting.remove(pick)
            p.now?.let { choice = it }
            carryChoice() // also when its screen was left; what is queued is saved with it now
            val all = others() + this
            all.forEach { it.answered() }
            // Until now the agent's record of the chat had to wait. After a refusal it can still say another model than the chat was opened with.
            if (p.waiting.isEmpty()) { p.now = null; keepChoice(); all.forEach { it.takeRecorded() } }
        }
    }

    /** With the model the chat shows by then. */
    private suspend fun askLevel(p: ChatPicks, sid: String) {
        if (p.chooser !== chooser || p.levelsTaken == p.levels || !choiceKnown) return
        val c = sendChoice()
        val levels = p.levels
        val model = c.model ?: return
        runCatching { graph.client(agentId)?.let { it.lockModel(sid, model, c.provider, c.options()); p.levelsTaken = levels; agentTook(p, c) } }
    }

    fun pickEffort(effort: String?) {
        picked = true; pickedBefore = true
        choice = choice.copy(effort = effort)
        levelKnown = true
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

    private fun choosing() { shared.chooser = chooser }
    /** The level or Fast was picked: the agent hears of it with the chat's model, once that is known: it would put the chat on another one's. */
    private fun lockChoice() {
        if (sessionId == null || choice.model == null || !choiceKnown) return
        asking.clear(); shared.levels++; choosing(); askNext()
    }

    // ------------------------------------------------------------ saved with the agent's settings

    /** Something is sent or queued with it: as much as is known of it is the chat's own from now on. */
    fun keep() { if (choiceKnown) keepChoice() else keepLevel() }

    /** [lastChosen] is what the chat shows now, also when its screen goes at once. Read as it is written, so the last one stays. A level picked with a model is saved once the agent has answered that: until then the one the chat had is. */
    fun keepChoice() {
        val sid = sessionId ?: planned ?: return
        if (levelKnown) levelFixed = true else levelGuessed = true
        val p = shared
        save { c -> c.withChosen(sid, choice.takeIf { choiceKnown }).let { if (levelKnown && p.waiting.isEmpty()) it.withLevel(sid, choice.effort) else it } }
    }
    /** The level alone: known before the chat's model is. */
    private fun keepLevel() {
        if (!levelKnown) { levelGuessed = true; return }
        levelFixed = true
        val sid = sessionId ?: planned ?: return
        val p = shared
        save { it.withLevel(sid, if (p.waiting.isEmpty()) choice.effort else p.takenLevel) }
    }
    /** A full phone forgets what was chosen, and nothing else. */
    private fun save(change: (AgentConfig) -> AgentConfig) {
        val a = agentId
        graph.scope.launch { try { graph.store.updateAgent(a, change) } catch (_: IOException) { } }
    }

    init {
        // Fast turned off, or a pick refused, after [chosen] was put away: the record knows. One for another model is older: it was changed elsewhere since.
        // So with the level: what was picked on another screen of the chat since is what it has.
        val session = chat.session
        choice = chosen?.let { c ->
            val kept = lastChosen?.takeIf { it.model == c.model || it.model == session?.model } ?: c
            kept.copy(effort = agent?.levels?.get(session?.id).let { if (it == null) c.effort else it.ifEmpty { null } })
        } ?: choiceOf(session?.model?.takeIf { !unanswered })
        // Answered while the app still ran (only its screen was built again): that is known.
        if (unanswered) shared.taken.takeIf { shared.waiting.isEmpty() && shared.takenKnown && it.model != null }?.let { t ->
            choice = (lastChosen?.takeIf { it.sameModel(t) } ?: t).copy(effort = choice.effort)
            choiceKnown = true
        }
        if (agent?.let { it.lastEffort != null && it.levelsFromMs == null } == true) save { it.copy(levelsFromMs = it.levelsFromMs ?: System.currentTimeMillis()) }
        shared.now?.let { choice = it; choiceKnown = true } // picked on a screen of this chat that was left since, or lies under this one: the agent hasn't answered yet
    }
}
