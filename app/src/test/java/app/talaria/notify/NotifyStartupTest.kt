package app.talaria.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.talaria.AppGraph
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import app.talaria.data.SoftCipher
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.ui.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Real startup: Main.immediate starts the notification collector inside the constructor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class NotifyStartupTest {
    @Test fun startupWithDefaultPreferencesCanDeliverNotices() = startup(NotifyPrefs())
    @Test fun startupWithHelpersEnabledCanDeliverNotices() = startup(NotifyPrefs(helpers = true))

    private fun startup(prefs: NotifyPrefs) {
        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dir = Files.createTempDirectory("notify-startup").toFile()
        val diskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ds = PreferenceDataStoreFactory.create(scope = diskScope) { File(dir, "prefs.preferences_pb") }
        val cipher = SoftCipher()
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val thread = Thread.currentThread()
        val oldHandler = thread.uncaughtExceptionHandler
        var graph: AppGraph? = null
        val fake = FakeHermes()
        fun until(condition: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!condition()) {
                assertTrue("startup errors: $errors", errors.isEmpty())
                assertTrue("timed out waiting for notification delivery", System.currentTimeMillis() < end)
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
        }
        try {
            val agent = AgentConfig("home", "Homelab", fake.baseUrl, 0L)
            runBlocking {
                val store = AppStore(ds, cipher)
                store.upsertAgent(agent, fake.apiKey)
                if (prefs != NotifyPrefs()) store.updateNotifyPrefs { prefs }
            }
            Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> errors.add(e) }
            val g = AppGraph(context, cipher = cipher, parentScope = scope, dataStore = ds,
                cacheDir = File(dir, "cache"), attachDir = File(dir, "attached"), observeProcess = true)
            graph = g
            assertTrue("startup errors: $errors", errors.isEmpty())
            g.keepAlive.value = true
            g.foreground.value = false
            ShadowLooper.idleMainLooper()
            val session = fake.newSession("Startup delivery")
            g.runs.begin(g.runs.prepare(agent, session.id, "startup", ModelChoice(null, null, null)))
            until { fake.runs.isNotEmpty() && g.runs.states.value.any { it.runId == fake.latestRun().id } }
            fake.latestRun().approval("startup-approval", "check disks", "Check the disks")
            val manager = Shadows.shadowOf(context.getSystemService(NotificationManager::class.java))
            until { manager.allNotifications.any { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.startsWith("Needs your approval · ") == true } }
            assertTrue("startup and delivery errors: $errors", errors.isEmpty())
        } finally {
            thread.uncaughtExceptionHandler = oldHandler
            graph?.runs?.trackers?.value?.forEach { it.cancel() }
            graph?.runScope?.cancel()
            scope.cancel(); diskScope.cancel(); fake.close(); dir.deleteRecursively()
        }
    }
}
