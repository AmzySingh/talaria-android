package app.talaria.home

import android.content.Context
import android.content.Intent
import app.talaria.MainActivity
import app.talaria.data.AgentConfig
import app.talaria.data.AppSettings
import app.talaria.run.RunUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 1.11.1 (#118): keeps the home-screen widget and the Quick Settings tile up to date from what the app already does: its
 * tasks, the chats it marks unread, and the app lock setting. No connection, timer or job of its own: when the app isn't
 * running they keep what they last showed (generic, if the lock was on).
 * [draw]: also redraw the placed widgets and the tile (the app; tests that only read [face] leave it off).
 */
class HomeSurfaces(
    private val context: Context,
    scope: CoroutineScope,
    states: Flow<List<RunUi>>,
    unread: Flow<Set<String>>,
    agents: Flow<List<AgentConfig>>,
    settings: Flow<AppSettings>,
    draw: Boolean,
) {
    /** Generic until the lock setting has been read (fail-closed); a setting that can't be read counts as on. */
    val face: StateFlow<HomeFace> = combine(
        states,
        unread.catch { emit(emptySet()) },
        agents,
        settings.map<AppSettings, Boolean?> { it.appLock }.catch { emit(true) },
    ) { s, u, a, lock -> homeFace(s, u, a.map { it.id }.toSet(), lock) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, HomeFace.GENERIC)

    init {
        if (draw) {
            live = this
            scope.launch { face.collect { HomeWidget.drawAll(context, it); TasksTile.refresh(context) } }
        }
    }

    companion object {
        /** The app's own, for the widget and the tile when the system asks them to draw. */
        @Volatile internal var live: HomeSurfaces? = null

        /** What they show now: generic while the app has none yet. */
        fun current(): HomeFace = live?.face?.value ?: HomeFace.GENERIC

        const val ACTION_HOME = "app.talaria.action.HOME"
        /** It said that something waits or works. (Its name is from when that was always the sheet of all tasks.) */
        const val ACTION_HOME_TASKS = "app.talaria.action.HOME_TASKS"

        /**
         * The app, which then goes to what waits as it is by then ([homeTarget]), after unlocking if the app lock is on. Never which
         * chat that is: an intent can be read. Its own actions, so it is never taken for a notice's intent, whose chat it would
         * otherwise replace.
         */
        fun openIntent(ctx: Context, announces: Boolean): Intent = Intent(ctx, MainActivity::class.java).apply {
            action = if (announces) ACTION_HOME_TASKS else ACTION_HOME
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

        fun requested(intent: Intent): Tap? = when (intent.action) { ACTION_HOME_TASKS -> Tap(true); ACTION_HOME -> Tap(false); else -> null }
    }

    /** One tap on the widget or the tile. [announced]: it said that something waits. Two taps are never equal. */
    class Tap(val announced: Boolean)
}
