package app.talaria

import app.talaria.data.AppSettings
import app.talaria.notify.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * App lock (§9). Fail-closed: until the setting has been read (off the main thread) the app counts as
 * locked and shows nothing; a setting that can't be read counts as "on".
 */
class AppLock(settings: Flow<AppSettings>, scope: CoroutineScope, active: Boolean) {
    /** Content must be hidden. */
    val locked = MutableStateFlow(active)
    /** The setting has been read: if still locked, show the lock screen (before that, a blank screen). */
    val known = MutableStateFlow(!active)
    /** Null until read. */
    @Volatile private var on: Boolean? = null
    @Volatile var unlockedOnce = false
    /** How long away before it locks again (#56); at once until the setting is read (fail-closed). */
    @Volatile private var lockAfterMs = 0L

    init {
        if (active) {
            Notifier.private = true // before any notice can post
            scope.launch { settings.catch { emit(AppSettings(appLock = true, lockAfterS = 0)) }.collect { lockAfterMs = it.lockAfterS.coerceIn(0, 300) * 1000L; apply(it.appLock) } }
        }
    }

    /** The lock has just been turned on: notices from before may still show titles and text. */
    var onTurnedOn: () -> Unit = {}

    private fun apply(lockOn: Boolean) {
        val turnedOn = on == false && lockOn
        on = lockOn
        Notifier.private = lockOn
        if (!lockOn) locked.value = false else if (!unlockedOnce) locked.value = true
        known.value = true
        if (turnedOn) onTurnedOn()
    }

    fun unlocked() { unlockedOnce = true; leftAt = 0L; locked.value = false } // the prompt's own screen isn't time away

    /** A window made now must be secure: the lock is on, or not known yet to be off (fail-closed). */
    val mayBeOn: Boolean get() = on != false

    /** Back on screen after being away: lock unless the lock is known to be off. */
    fun onReturn(awayMs: Long) { if (on != false && (awayMs < 0 || awayMs >= lockAfterMs)) locked.value = true }

    /** When the app's screen last went away (0: it hasn't since it came back). A turn of the screen isn't leaving. */
    @Volatile private var leftAt = 0L
    /** The screen went away (#56: the activity's own stop, at once; the process's comes ~0.7 s late and not at all for a quick return). */
    fun left(now: Long) { leftAt = now }
    /** The screen is back: lock if it was away long enough. Counted once. */
    fun back(now: Long) { val at = leftAt; leftAt = 0L; if (at > 0) onReturn(now - at) }

    companion object {
        /** The choices offered in Settings, in seconds: at once, 30 s, 1 min, 5 min. */
        val LOCK_AFTER_CHOICES = listOf(0, 30, 60, 300)
    }
}
