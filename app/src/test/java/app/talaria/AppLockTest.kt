package app.talaria

import app.talaria.data.AppSettings
import app.talaria.notify.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AppLockTest {
    private val settings = MutableSharedFlow<AppSettings>()
    private fun lock(from: Flow<AppSettings> = settings) = AppLock(from, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), active = true)
    private fun set(on: Boolean) = runBlocking { settings.emit(AppSettings(appLock = on)) }
    @After fun tearDown() { Notifier.private = false }

    @Test fun nothingIsShownUntilTheSettingIsRead() {
        val l = lock()
        assertTrue(l.locked.value); assertFalse(l.known.value); assertTrue(Notifier.private)
        set(false)
        assertFalse(l.locked.value); assertTrue(l.known.value); assertFalse(Notifier.private)
    }

    /** #56: whether a new window must be secure right away (a screen made again on a turn, unlocked): unless the lock is known to be off. */
    @Test fun aNewWindowIsSecureUnlessTheLockIsKnownOff() {
        val l = lock()
        assertTrue("not read yet: secure", l.mayBeOn)
        set(true); l.unlocked()
        assertTrue("on and unlocked: still secure", l.mayBeOn)
        set(false)
        assertFalse(l.mayBeOn)
    }

    /** #56: the owner's choice of how long away before it asks again. */
    @Test fun itAsksAgainAfterTheChosenTime() {
        val l = lock()
        runBlocking { settings.emit(AppSettings(appLock = true, lockAfterS = 300)) }; l.unlocked()
        l.onReturn(60_000); assertFalse("a minute away, 5 chosen", l.locked.value)
        l.onReturn(300_000); assertTrue(l.locked.value)
        runBlocking { settings.emit(AppSettings(appLock = true, lockAfterS = 0)) }; l.unlocked()
        l.onReturn(500); assertTrue("at once", l.locked.value)
    }

    /** "At once": the screen going away and straight back locks; a turn of the screen (no leaving) doesn't. */
    @Test fun atOnceCountsTheScreenLeavingNotATurn() {
        val l = lock()
        runBlocking { settings.emit(AppSettings(appLock = true, lockAfterS = 0)) }; l.unlocked()
        l.back(1_000); assertFalse("a turn: the screen never left", l.locked.value)
        l.left(2_000); l.back(2_300); assertTrue("away 0.3 s, at once", l.locked.value)
        l.unlocked(); l.back(9_000); assertFalse("counted once: back again without leaving isn't away", l.locked.value)
    }

    /** The unlock prompt's own screen (Android 10's PIN page) stops the app: unlocking clears that, so it doesn't lock again. */
    @Test fun unlockingIsNotLeaving() {
        val l = lock()
        runBlocking { settings.emit(AppSettings(appLock = true, lockAfterS = 0)) }
        l.left(1_000); l.unlocked(); l.back(1_200)
        assertFalse("no loop", l.locked.value)
    }

    /** Settings that can't be read count as the lock on, at once. */
    @Test fun unreadableSettingsLockAtOnce() {
        val l = lock(flow { throw IOException("disk") })
        l.unlocked(); l.left(1_000); l.back(1_500)
        assertTrue(l.locked.value)
    }

    @Test fun lockOnStaysLockedUntilUnlocked() {
        val l = lock()
        set(true)
        assertTrue(l.locked.value); assertTrue(l.known.value); assertTrue(Notifier.private)
        l.unlocked()
        assertFalse(l.locked.value)
        set(true) // another setting changed
        assertFalse(l.locked.value)
        l.onReturn(5_000); assertFalse(l.locked.value)
        l.onReturn(31_000); assertTrue(l.locked.value)
    }

    /** Council: notices from before may still show titles and text. */
    @Test fun turningItOnTakesEarlierNoticesBack() {
        val l = lock(); var n = 0; l.onTurnedOn = { n++ }
        set(true); assertEquals("on from the start: nothing was shown", 0, n)
        set(false); assertEquals(0, n); set(true); assertEquals(1, n); set(true); assertEquals(1, n)
    }

    @Test fun returningBeforeTheSettingIsKnownKeepsItHidden() {
        val l = lock()
        l.onReturn(60_000)
        assertTrue(l.locked.value)
        set(false)
        assertFalse(l.locked.value)
        l.onReturn(60_000)
        assertFalse(l.locked.value)
    }

    @Test fun unreadableStorageCountsAsLocked() {
        val l = lock(flow { throw IOException("disk") })
        assertTrue(l.locked.value); assertTrue(l.known.value)
    }
}
