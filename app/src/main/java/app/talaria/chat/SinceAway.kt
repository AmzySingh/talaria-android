package app.talaria.chat

import androidx.compose.runtime.mutableStateMapOf
import app.talaria.run.RunTracker
import app.talaria.run.RunUi

/**
 * #64: the steps each working task had on screen when this chat was last left (the app going off screen), so coming
 * back can say how many came since. What was on screen, not what the stream did: reconnects and their order don't
 * change it. Not saved: after the app is killed, nothing is said.
 */
class SinceAway {
    /** By task. */
    val lookedSteps = mutableStateMapOf<String, Int>()
    /** The last step count and words of a task this screen let go of (finished and merged) while a look-away was kept for it. */
    private val doneSteps = mutableStateMapOf<String, Pair<Int, String>>()

    /** Behind the app lock nothing has been seen since the last time: what was recorded then stays. */
    fun leftScreen(live: List<RunUi>, locked: Boolean) { if (!locked) live.filter { it.outcome == null }.forEach { lookedSteps[it.localId] = it.toolCount } }
    /** The screen lets go of the task: finished while away still says so. */
    fun letGo(s: RunUi) { if (s.localId in lookedSteps) doneSteps[s.localId] = s.toolCount to s.userText }
    fun seen(localId: String) { lookedSteps.remove(localId); doneSteps.remove(localId) }

    /** Steps on screen now that weren't when the chat was left; 0 when it wasn't left with this task working. */
    fun newSince(localId: String, all: List<RunTracker>): Int {
        val before = lookedSteps[localId] ?: return 0
        val now = all.firstOrNull { it.localId == localId }?.state?.value?.toolCount ?: doneSteps[localId]?.first ?: return 0
        return (now - before).coerceAtLeast(0)
    }
    /** The words of a task this screen has let go of, to name it where it's no longer the task shown. */
    fun doneText(localId: String): String? = doneSteps[localId]?.second
}
