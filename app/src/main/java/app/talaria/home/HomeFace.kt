package app.talaria.home

import android.service.quicksettings.Tile
import app.talaria.data.chatKey
import app.talaria.run.RunUi
import app.talaria.ui.common.TaskCounts
import app.talaria.ui.common.countsWords
import app.talaria.ui.common.trackedTasks

/**
 * 1.11.1 (#118): what the home-screen widget and the Quick Settings tile show. Counts only, never a chat's title or words.
 * [private]: the app lock is on, or not yet known to be off (fail-closed): a generic launcher only, on every surface.
 */
data class HomeFace(val private: Boolean = true, val needYou: Int = 0, val working: Int = 0, val toRead: Int = 0, val toCheck: Int = 0) {
    /** What waits for a look: a question or an approval, a task nobody knows the state of ([toCheck]), and chats with news. */
    val toReview: Int get() = if (private) 0 else needYou + toCheck + toRead
    /** The wing is open while something waits for a look or an agent works, folded when there's nothing new (VIS-14: the same beside "Chats"). */
    val wingsOpen: Boolean get() = !private && toReview + working > 0
    /** It says that something waits or works: a tap goes there ([homeTarget]). */
    val announces: Boolean get() = !private && toReview + working > 0

    /**
     * OUT-7: what is true, the most urgent first, in the app's own words ([countsWords]): who needs the owner, a task nobody
     * knows the state of, what is there to read, what works.
     */
    private val parts: List<String> get() = if (private) emptyList() else listOf(countsWords(needYou, 0, 0), countsWords(0, 0, toCheck), countsWords(0, 0, 0, toRead), countsWords(0, working, 0)).filter { it.isNotEmpty() }

    /** "1 needs you", "2 to read", "1 working", "Nothing new"; just "Talaria" when private. The tile says no more than this. */
    val headline: String get() = if (private) "Talaria" else parts.firstOrNull() ?: "Nothing new"
    /** Gold is for what needs the owner, nothing else. */
    val urgent: Boolean get() = !private && needYou > 0

    /** The rest, under it: "2 to read · 1 working". */
    val detail: String get() = parts.drop(1).joinToString(" · ")

    /** What TalkBack says for the whole widget. */
    val spoken: String get() = if (private) "Talaria" else listOf("Talaria", headline, detail).filter { it.isNotEmpty() }.joinToString(". ")

    companion object { val GENERIC = HomeFace() }
}

/**
 * The face from what the app already follows: its tasks ([RunUi]s, as the tasks sheet counts them) and the chats it marked
 * unread. Only agents still set up count. [lockOn]: null until the setting has been read, which counts as on.
 */
fun homeFace(states: List<RunUi>, unread: Set<String>, agentIds: Set<String>, lockOn: Boolean?): HomeFace {
    if (lockOn != false) return HomeFace.GENERIC
    val followed = trackedTasks(states).filter { it.agentId in agentIds }
    val tasks = TaskCounts(followed)
    // A chat with a task is said once, as in the tasks sheet and for the tap.
    val toRead = (unread - followed.map { chatKey(it.agentId, it.sessionId!!) }.toSet()).count { key -> key.substringBefore('/') in agentIds }
    return HomeFace(private = false, needYou = tasks.needYou, working = tasks.working, toRead = toRead, toCheck = tasks.toCheck)
}

/** OUT-4: where a tap on the widget or the tile goes. */
sealed interface HomeTarget {
    data class Chat(val agentId: String, val sessionId: String) : HomeTarget
    data object Tasks : HomeTarget
    data object List : HomeTarget
}

/**
 * What the widget and the tile announce, as it is when they are tapped (they may have been drawn a while ago, or say nothing
 * while the app is locked): one chat, that chat; several, with one that works or waits, the sheet of all tasks (it lists what is
 * to read too); several only to read, the list. Null: nothing now.
 */
fun homeTarget(states: List<RunUi>, unread: Set<String>, agentIds: Set<String>): HomeTarget? {
    val tasks = trackedTasks(states).filter { it.agentId in agentIds }.map { it.agentId to it.sessionId!! }.toSet()
    val all = tasks + unread.map { it.substringBefore('/') to it.substringAfter('/', "") }.filter { (a, id) -> a in agentIds && id.isNotEmpty() }
    return when {
        all.isEmpty() -> null
        all.size == 1 -> all.single().let { (a, id) -> HomeTarget.Chat(a, id) }
        tasks.isNotEmpty() -> HomeTarget.Tasks
        else -> HomeTarget.List
    }
}

/** The Quick Settings tile: its label, the line under it, and whether it is lit. */
data class TileLook(val label: String, val subtitle: String?, val state: Int)

fun tileLook(face: HomeFace): TileLook =
    if (face.private) TileLook("Talaria", null, Tile.STATE_INACTIVE)
    else TileLook("Talaria", face.headline, if (face.toReview > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE)
