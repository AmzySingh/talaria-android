package app.talaria

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.talaria.notify.Notifier
import app.talaria.ui.TalariaRoot
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import app.talaria.ui.theme.dressWindow

@OptIn(ExperimentalComposeUiApi::class)
class MainActivity : FragmentActivity() {
    private val graph get() = (application as TalariaApp).graph
    internal val toaster = app.talaria.ui.common.Toaster()

    /** App lock on: nothing of the app on its card in the list of recent apps (§9). */
    internal val cover by lazy { RecentsCover(this) { graph.lock.mayBeOn } }
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) { super.onTopResumedActivityChanged(isTopResumedActivity); if (isTopResumedActivity) cover.show() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) cover.show() }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent) = cover.takes(ev) || super.dispatchTouchEvent(ev)

    // #56: the app lock counts time away from the screen's own stop and start (the process's are debounced ~0.7 s, so a
    // quick return would never count); a turn of the screen isn't leaving.
    override fun onStart() { super.onStart(); graph.lock.back(android.os.SystemClock.elapsedRealtime()); cover.onStart() }
    override fun onStop() { super.onStop(); cover.onStop(); if (!isChangingConfigurations) { graph.lock.left(android.os.SystemClock.elapsedRealtime()); graph.leaving(true) } }

    // A task that ends just after the owner left is still told of (the process's own stop comes 1-2 s later).
    override fun onResume() { super.onResume(); graph.leaving(false) }
    // Side by side with another app, Android 10 pauses this one while it can still be read: only its real going away counts there.
    override fun onPause() { if (!isInMultiWindowMode) graph.leaving(true); super.onPause() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dressWindow(graph.look.value, T.palette)
        if (savedInstanceState == null) handle(intent) // not again when the activity is recreated
        else savedInstanceState.getString(SHARED)?.let { graph.shared.compareAndSet(null, SharedText(it, savedInstanceState.getBoolean(SHARED_CUT), savedInstanceState.getBoolean(SHARED_DEFUSED), savedInstanceState.getStringArrayList(SHARED_FILES).orEmpty(), savedInstanceState.getStringArrayList(SHARED_COLLECTED))) }
        // Before the first frame, and before any sheet or dialog can open (they take the window's flag when made): also when
        // the screen is made again unlocked (a turn, a theme change), while the setting is read again (#56).
        if (graph.locked.value || graph.lock.mayBeOn) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // With app lock on, hide the app's content from screenshots and the picture Android keeps for the recent apps ([cover]: the card before that).
        lifecycleScope.launch {
            graph.store.settings.collect { st ->
                if (st.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        if (savedInstanceState?.getBoolean(COVERED) == true) cover.hide() // made again while the list of recent apps was over it
        setContent {
            val look by graph.look.collectAsState()
            TalariaTheme(look) {
                val shown = T.palette
                LaunchedEffect(look, shown) { dressWindow(look, shown) }
                // Test tags as view ids, for on-device automation (uiautomator), only in the builds it runs on: a release
                // doesn't hand every app with accessibility access a map of its controls and the ids in them.
                Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = BuildConfig.ALLOW_LOCAL_HTTP }) {
                    TalariaRoot(graph, onUnlock = ::unlock, onConfirm = ::confirm, toaster = toaster)
                    RecentsCoverPage(cover)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** A share the owner hasn't answered yet outlives the app being closed by the phone. Answered, it is gone. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(COVERED, cover.covered)
        graph.shared.value?.let { outState.putString(SHARED, it.text); outState.putBoolean(SHARED_CUT, it.cut); outState.putBoolean(SHARED_DEFUSED, it.defused); outState.putStringArrayList(SHARED_FILES, ArrayList(it.files)); it.collected?.let { c -> outState.putStringArrayList(SHARED_COLLECTED, ArrayList(c)) } }
    }

    /** Shared text, or a notification tap: open that chat. */
    private fun handle(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // the recent-apps list replays the last one: that was answered then
        graph.homeRequest.value = app.talaria.home.HomeSurfaces.requested(intent) // the widget or the tasks tile; one still waiting gives way to whatever was tapped since
        if (graph.homeRequest.value != null) { graph.openRequest.value = null; graph.tasksRequest.value = null; return } // nor does a notice tapped before it, behind the lock
        Share.read(intent)?.let { graph.shared.value = it; return } // never also taken for a notification
        if (intent.getBooleanExtra(Notifier.EXTRA_TASKS, false)) { graph.tasksRequest.value = Any(); return }
        app.talaria.chat.Playbooks.requested(intent)?.let { graph.playbookRequest.value = it; return } // #118: a launcher shortcut
        app.talaria.home.Shortcuts.requested(intent)?.let { graph.newChatRequest.value = it; return } // #159: "New chat with …" on the app's icon
        // 1.11.1 (#118): the Capture tile.
        if (intent.action == app.talaria.home.CaptureTile.ACTION_CAPTURE) { graph.captureRequest.value = Any(); return }
        val agent = intent.getStringExtra(Notifier.EXTRA_AGENT) ?: return
        val session = intent.getStringExtra(Notifier.EXTRA_SESSION) ?: return
        graph.openRequest.value = app.talaria.AppGraph.OpenRequest(agent, session)
    }

    private companion object { const val SHARED = "shared"; const val SHARED_CUT = "sharedCut"; const val SHARED_DEFUSED = "sharedDefused"; const val SHARED_FILES = "sharedFiles"; const val SHARED_COLLECTED = "sharedCollected"; const val COVERED = "covered" }

    /** Before the app lock is turned off or made to wait longer: the phone's own lock, as for unlocking. A phone without one can't be asked (nor can the lock work), so it goes ahead. */
    fun confirm(then: () -> Unit) {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            // Only no screen lock at all goes ahead: anything else (busy, an update pending, unknown) may pass, so nothing changes.
            if (getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == false) then() else toaster.show("Couldn't check it's you. Try again.")
            return
        }
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { graph.lock.unlocked(); then() } // its own screen isn't time away
        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Confirm it's you").setAllowedAuthenticators(authenticators).build())
    }

    /** §9 app lock: the phone's own screen lock or fingerprint. */
    fun unlock() {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            // The phone has no screen lock (any more): stay locked and send the owner to set one up.
            graph.lockProblem.value = true
            return
        }
        graph.lockProblem.value = false
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                graph.lock.unlocked()
            }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Talaria")
                .setAllowedAuthenticators(authenticators)
                .build()
        )
    }
}
