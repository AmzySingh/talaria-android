package app.talaria.ui

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.talaria.AppGraph
import app.talaria.data.AgentConfig
import app.talaria.data.SoftCipher
import app.talaria.fake.FakeHermes
import app.talaria.run.queue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files

/** Robolectric runs this instead of TalariaApp so tests build their own graph. */
class TestApp : Application() {
    override fun onCreate() { super.onCreate(); ChangeNotifier.restart(); vpn(this) }
    /** Robolectric ends every test with this: whatever a test's harnesses and agents still run stops here, not in the next test. */
    override fun onTerminate() { UiHarness.closeAll(); FakeHermes.closeAll(); super.onTerminate() }

    /** Tailscale is on, as usual. A test about the opposite says so itself. */
    private fun vpn(app: Application) {
        val shadow = org.robolectric.Shadows.shadowOf(app.getSystemService(android.net.ConnectivityManager::class.java)); val n = org.robolectric.shadows.ShadowNetwork.newInstance(102)
        shadow.addNetwork(n, null); shadow.setNetworkCapabilities(n, org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().also { org.robolectric.Shadows.shadowOf(it).addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN) })
    }
}

/**
 * A new notifier of state changes for every test. Compose has one for the whole process, woken by a message on the main
 * thread; Robolectric empties that queue between tests, and with the message in it Compose's own never wakes again: every
 * later test then spins for 60 s until AppNotIdleException. On a phone the queue is never emptied. See [NotIdleTest].
 */
private object ChangeNotifier {
    private var old: androidx.compose.runtime.snapshots.ObserverHandle? = null
    fun restart() {
        old?.dispose()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val posted = java.util.concurrent.atomic.AtomicBoolean()
        val tell = Runnable { posted.set(false); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        old = androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver { if (posted.compareAndSet(false, true)) main.post(tell) }
        main.post(tell) // what the last test left behind
    }
}

/**
 * Compose's own rule runs effects unconfined: a state change announced on another thread then draws on that thread, at the
 * same time as the main one. On a phone everything runs on the main thread, and so it does here.
 * Only for the groups that failed most: elsewhere one test (skipIsReachableUnderALongQuestion) never comes to rest with it.
 */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun mainThreadComposeRule() = androidx.compose.ui.test.junit4.createComposeRule(kotlinx.coroutines.test.StandardTestDispatcher())

/** Storage whose writes, once done, are only answered when [gate] opens: what the owner does while something is being saved. */
class HeldStore(private val inner: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    @Volatile var held = 0
    override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) =
        inner.updateData(transform).also { gate?.let { held++; it.await() } }
}

/** A real [AppGraph] wired to [FakeHermes] servers, with JVM-safe storage. Closed when the test ends ([TestApp.onTerminate]). */
class UiHarness(vararg agents: Pair<String, FakeHermes>, restartOf: UiHarness? = null, timing: app.talaria.run.Timing = app.talaria.run.Timing(), boot: (() -> Pair<String, Long>)? = null, inFront: Boolean = true, wrap: (androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) -> androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> = { it }, wrapCipher: (app.talaria.data.SecretCipher) -> app.talaria.data.SecretCipher = { it },
                /** #203: the network under the agents, and the phone's own news of it (as on a phone). */
                http: okhttp3.OkHttpClient = app.talaria.api.HermesClient.defaultHttp(), observeProcess: Boolean = false) {
    val context: Application = ApplicationProvider.getApplicationContext()
    private val dir: File = restartOf?.dir ?: Files.createTempDirectory("talaria-ui").toFile()
    /** Pass an earlier harness as restartOf to build a fresh graph on the same storage: the app was killed and reopened. */
    private val dsScope: CoroutineScope = restartOf?.dsScope ?: CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val ds: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> =
        restartOf?.ds ?: PreferenceDataStoreFactory.create(scope = dsScope) { File(dir, "prefs.preferences_pb") }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val graph: AppGraph
    val folder: File get() = dir
    /** What is really in storage, whatever the app is made to believe about it. */
    val rawStore by lazy { app.talaria.data.AppStore(ds, cipher) }

    init {
        val colors = listOf(0xFF5EEAD4, 0xFFA5B4FC)
        if (restartOf == null) runBlocking {
            val store = app.talaria.data.AppStore(ds, cipher)
            agents.forEachIndexed { i, (name, fake) ->
                store.upsertAgent(AgentConfig("agent-$i", name, fake.baseUrl, colors[i % 2], lastModel = "anthropic/claude-sonnet-5-5", lastProvider = "openrouter"), fake.apiKey)
            }
            if (agents.isNotEmpty()) store.setLastAgent("agent-0")
        }
        graph = AppGraph(context, cipher = wrapCipher(cipher), parentScope = scope, cacheDir = File(dir, "cache"), http = http, observeProcess = observeProcess, bootNow = { (boot?.invoke() ?: ("1" to System.nanoTime() / 1_000_000)).let { app.talaria.run.Boot(it.first, it.second) } }, dataStore = wrap(ds), timing = timing, attachDir = File(dir, "attached"), startsInFront = inFront)
        open += this
    }

    /**
     * "Send after it finishes" as a chat does it ([app.talaria.run.queue]). From another thread: a store write waited for on the main thread can hang the test.
     */
    fun queue(t: app.talaria.run.RunTracker, text: String): Boolean {
        var out: Boolean? = null
        val w = Thread { out = runBlocking { graph.runs.queue(t, text) } }.apply { start() }
        val end = System.currentTimeMillis() + 15_000
        while (w.isAlive && System.currentTimeMillis() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(2) }
        return out ?: error("not queued in 15 s")
    }

    /** Saves something as the app would. From another thread, for the same reason: `runBlocking` for a write on the main thread can hang the test. */
    fun write(work: suspend app.talaria.data.AppStore.() -> Unit) {
        var failed: Throwable? = null
        val w = Thread { try { runBlocking { graph.store.work() } } catch (e: Throwable) { failed = e } }.apply { start() }
        val end = System.currentTimeMillis() + 15_000
        while (w.isAlive && System.currentTimeMillis() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(2) }
        failed?.let { throw it }; check(!w.isAlive) { "not saved in 15 s" }
    }

    private fun close() {
        graph.runs.trackers.value.forEach { it.cancel() }
        graph.runScope.cancel(); scope.cancel(); dsScope.cancel()
        dir.deleteRecursively()
    }

    companion object {
        private val cipher = SoftCipher()
        private val open = java.util.Collections.synchronizedList(mutableListOf<UiHarness>())
        /** Every harness made since the last test ended: their tasks, retries and storage stop, and their files go. */
        fun closeAll() { val all = synchronized(open) { open.toList().also { open.clear() } }; all.forEach { runCatching { it.close() } } }
    }
}
