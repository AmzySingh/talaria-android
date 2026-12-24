package app.talaria

import android.app.KeyguardManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** 1.9.3: the app lock is turned off or made to wait longer only after the phone's own lock, or on a phone that has none. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TalariaApp::class)
class AppLockConfirmTest {
    private val app get() = ApplicationProvider.getApplicationContext<TalariaApp>()
    private fun phone(screenLock: Boolean, answers: Boolean): MainActivity {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(screenLock)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(app.getSystemService(android.hardware.biometrics.BiometricManager::class.java)).apply {
            setCanAuthenticate(answers)
            if (answers) setAuthenticatorType(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        }
        return Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get().also { ShadowLooper.idleMainLooper() }
    }
    /** The phone's own prompt was asked for: androidx's prompt fragment is there. */
    private fun asked(a: MainActivity) = a.supportFragmentManager.fragments.firstOrNull { it.javaClass.name.startsWith("androidx.biometric.") }

    @Test fun noScreenLockGoesAhead() {
        val a = phone(screenLock = false, answers = false); var done = false
        a.confirm { done = true }; ShadowLooper.idleMainLooper()
        assertTrue(done); assertNull(a.toaster.plain); assertNull(asked(a))
    }
    /** Busy, an update pending, or anything else the phone answers: nothing changes, and it says so. */
    @Test fun anyOtherAnswerChangesNothing() {
        val a = phone(screenLock = true, answers = false); var done = false
        a.confirm { done = true }; ShadowLooper.idleMainLooper()
        assertFalse(done); assertEquals("Couldn't check it's you. Try again.", a.toaster.plain?.text); assertNull(asked(a))
    }
    @Test fun aLockThatAnswersIsAsked() {
        val a = phone(screenLock = true, answers = true); var done = false
        a.confirm { done = true }; ShadowLooper.idleMainLooper()
        assertFalse("not before the phone's lock", done); assertNull(a.toaster.plain); assertNotNull(asked(a))
    }
}
