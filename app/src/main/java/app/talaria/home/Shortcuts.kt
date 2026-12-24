package app.talaria.home

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.talaria.MainActivity
import app.talaria.R
import app.talaria.data.AgentConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine

/**
 * 1.12.0 (#159): all that Talaria has to do with the launcher's shortcuts. "New chat with {agent}" when the app's icon is
 * held: the agents used most first, as many as Android takes. And the playbooks the owner put on the home screen
 * ([app.talaria.chat.Playbooks]), which are never counted, moved or taken away for those.
 * A shortcut only opens the app, behind its lock. It carries an id, nothing in it is ever sent, and it needs no permission.
 */
object Shortcuts {
    const val ACTION_NEW_CHAT = "app.talaria.action.NEW_CHAT"
    const val EXTRA_WITH = "app.talaria.extra.NEW_CHAT_WITH"
    /** With the app lock on there is only this one: the launcher shows a shortcut's words to whoever holds the phone. */
    const val PLAIN = "new-chat"
    fun idFor(agentId: String) = "agent-$agentId"

    /** One tap on "New chat". [agentId] null: with whichever agent was used last. */
    class NewChat(val agentId: String?)

    fun requested(intent: Intent?): NewChat? = intent?.takeIf { it.action == ACTION_NEW_CHAT }?.let { NewChat(it.getStringExtra(EXTRA_WITH)) }

    /** The agents (id, name) in the order they are offered. As often used: in the owner's own order. */
    fun mostUsed(agents: List<AgentConfig>, uses: Map<String, Int>): List<Pair<String, String>> = agents.sortedByDescending { uses[it.id] ?: 0 }.map { it.id to it.name }

    /** Keeps them up to date. What Android refused (it slows an app that isn't on screen) is tried again when the app comes or goes ([moments]). */
    suspend fun follow(context: Context, agents: StateFlow<List<AgentConfig>>, uses: Flow<Map<String, Int>>, lockOn: Flow<Boolean>, moments: Flow<Any>) {
        var done: Pair<List<Pair<String, String>>, Boolean>? = null
        // A setting that can't be read counts as on (§9): no names then.
        combine(agents, uses, lockOn.catch { emit(true) }, moments) { a, u, lock, _ -> mostUsed(a, u) to lock }
            .collect { want -> if (want != done && publishNow(context, want.first, want.second, agents)) done = want }
    }

    /** [want] may be from before a removal: an agent that has gone since isn't offered, nor its greyed shortcut brought back. */
    internal fun publishNow(context: Context, want: List<Pair<String, String>>, lockOn: Boolean, now: StateFlow<List<AgentConfig>>): Boolean =
        synchronized(this) { publish(context, want.filter { (id, _) -> now.value.any { it.id == id } }, lockOn) }

    /** False: the launcher didn't take them. */
    fun publish(context: Context, agents: List<Pair<String, String>>, lockOn: Boolean): Boolean = runCatching {
        val all = agents.mapIndexed { i, (id, name) ->
            info(context, idFor(id), name, "New chat with $name", Intent(context, MainActivity::class.java).setAction(ACTION_NEW_CHAT).putExtra(EXTRA_WITH, id), rank = i)
        }
        val plain = info(context, PLAIN, "New chat", "New chat", Intent(context, MainActivity::class.java).setAction(ACTION_NEW_CHAT))
        // One the owner dragged to the home screen follows a new name also when it isn't among those offered.
        if (all.isNotEmpty()) ShortcutManagerCompat.updateShortcuts(context, all)
        ShortcutManagerCompat.setDynamicShortcuts(context, if (all.isEmpty()) emptyList() else if (lockOn) listOf(plain) else all.take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)))
    }.getOrDefault(false)

    /** A removed agent's: off the icon at once; on the home screen (only the launcher can take it away) greyed, saying so. */
    fun agentRemoved(context: Context, agentId: String) = synchronized(this) { disable(context, idFor(agentId), "This agent was removed from Talaria.") }

    // ---- for any shortcut ----

    fun info(context: Context, id: String, short: String, long: String, intent: Intent, rank: Int = 0): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, id).setShortLabel(short.take(SHORT_LABEL)).setLongLabel(long)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher)).setIntent(intent).setRank(rank).build()
    private const val SHORT_LABEL = 25

    /** Asks the launcher to put it on the home screen (Android shows its own confirmation). False when the launcher can't. */
    fun pin(context: Context, info: ShortcutInfoCompat): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context) && runCatching { ShortcutManagerCompat.requestPinShortcut(context, info, null) }.getOrDefault(false)

    fun disable(context: Context, id: String, why: String) { runCatching { ShortcutManagerCompat.disableShortcuts(context, listOf(id), why) } }
    fun enable(context: Context, info: ShortcutInfoCompat) { runCatching { ShortcutManagerCompat.enableShortcuts(context, listOf(info)) } }
}
