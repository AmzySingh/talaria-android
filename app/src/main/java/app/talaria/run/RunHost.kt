package app.talaria.run

import app.talaria.api.MessageDto
import app.talaria.attach.Attached
import app.talaria.history.AddedWords
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What the run needs from the rest of the app. Injected so tests can drive it against a fake server. */
interface RunHost {
    /** May the run follow its stream now (app visible, or the foreground service is running)? */
    val foreground: StateFlow<Boolean>
    /** Is the app actually on screen? "Can't reach" only counts time the user is looking (§6.3). */
    val visible: StateFlow<Boolean> get() = foreground
    /** #223: on screen, and not behind the app lock. */
    val looking: Flow<Boolean> get() = visible
    fun now(): Long
    fun boot(): Boot = Boot("", System.nanoTime() / 1_000_000)
    /** The message as it goes to the agent; null if something attached to it is gone from the phone. */
    suspend fun input(state: RunUi): JsonElement? = JsonPrimitive(state.userText)
    /** #181: raw attachment bytes for [state], kept in memory across clean deferrals so automatic retries can re-persist them before posting. */
    suspend fun readAttachments(state: RunUi): List<Pair<Attached, ByteArray>>? = emptyList()
    /** #181: re-persists exact attachment bytes to disk before an automatic retry posts, so lost responses and restarts remain recoverable. */
    suspend fun restoreAttachments(items: List<Pair<Attached, ByteArray>>) {}
    /** The agent has it, and that is saved: what was attached needn't be kept any longer to send it. */
    fun delivered(state: RunUi) {}
    /** #204: what a message goes out with in a chat whose own model wasn't known when it was sent; [ask] gets that from the agent (null: it names none). */
    suspend fun ownChoice(state: RunUi, effort: String?, ask: suspend () -> String?): ModelChoice = ModelChoice(ask(), null, effort)
    /** The chat was just made for a task: its turn to say the chat's model, before any pick made in it ([app.talaria.chat.ChatPicks.firstTurn]). Null: that is out of date. */
    fun firstTurn(agentId: String, sessionId: String): (() -> Unit)? = {}
    suspend fun persist(state: RunUi)
    suspend fun forget(state: RunUi)
    /** The questions of the other tasks the app knows of in this chat. */
    fun otherQuestions(state: RunUi): Set<String> = emptySet()
    /** The task is over: puts what [rows] (null: unreadable) don't hold of its reply in a safe place, before its record goes. */
    suspend fun keepReply(state: RunUi, rows: List<MessageDto>?) {}
    /** #223: what was added to the task is saved as [state] has it. */
    suspend fun saveAdded(state: RunUi) {}
    /** #223: what was added to an earlier, failed task of this chat and may still reach the agent in this one: its own from here on. */
    suspend fun leftAdded(state: RunUi): List<AddedWords> = emptyList()
    fun settled(tracker: RunTracker) {}
    /** #193: it is about to be let go of ([settled] follows): how it ended is known from here on, so its row never lacks it. */
    fun ending(state: RunUi) {}
    /** Seen as it happens, for a small movement on the screen; nothing depends on it. */
    fun happened(moment: Moment) {}
}

/** The phone's running clock, sleep included: never set back, and new with every start of the phone. */
class Boot(val id: String, val elapsedMs: Long)
