package app.talaria.notify

import android.app.Application
import android.net.ConnectivityManager
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.talaria.AppGraph
import app.talaria.api.HermesClient
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import app.talaria.data.SoftCipher
import app.talaria.fake.FakeHermes
import app.talaria.home.HomeSurfaces
import app.talaria.ui.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetwork
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** RUN-10, DATA-3: connections that died while the phone was offline or asleep are dropped before anything uses them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class ComingBackTest {
    /** As Android: a socket closed on the main thread throws (NetworkOnMainThreadException). */
    private class OffMain : SocketFactory() {
        private class S : Socket() { override fun close() { if (Looper.myLooper() == Looper.getMainLooper()) throw RuntimeException("network on the main thread"); super.close() } }
        override fun createSocket(): Socket = S()
        override fun createSocket(host: String?, port: Int): Socket = error("not used")
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = error("not used")
        override fun createSocket(host: InetAddress?, port: Int): Socket = error("not used")
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = error("not used")
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val dir = Files.createTempDirectory("coming-back").toFile()
    private val diskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fake = FakeHermes()
    private val http = HermesClient.defaultHttp().newBuilder().socketFactory(OffMain()).build()
    private var graph: AppGraph? = null

    @After fun tearDown() {
        graph?.runScope?.cancel(); scope.cancel(); diskScope.cancel(); fake.close()
        Thread { http.connectionPool.evictAll() }.start()
        dir.deleteRecursively(); HomeSurfaces.live = null; Notifier.private = false
    }

    private fun until(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!cond()) { assertTrue("not in time: $what; ${http.connectionPool.connectionCount()} left", System.currentTimeMillis() < end); ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    }
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) } }

    private fun graph(): AppGraph {
        val ds = PreferenceDataStoreFactory.create(scope = diskScope) { File(dir, "prefs.preferences_pb") }
        val cipher = SoftCipher()
        runBlocking { AppStore(ds, cipher).upsertAgent(AgentConfig("home", "Homelab", fake.baseUrl, 0L), fake.apiKey) }
        return AppGraph(context, cipher = cipher, parentScope = scope, http = http, dataStore = ds, cacheDir = File(dir, "cache"), attachDir = File(dir, "attached"), observeProcess = true).also { graph = it }
    }
    /** Two idle connections, as after two requests at once. */
    private fun warm(g: AppGraph) {
        fake.healthDelayMs = 300
        val w = Thread { runBlocking { (1..2).map { async(Dispatchers.IO) { g.client("home")!!.health() } }.awaitAll() } }.apply { start() }
        until("two requests") { !w.isAlive }
        until("two idle connections") { http.connectionPool.idleConnectionCount() == 2 }
    }
    private fun network() = Shadows.shadowOf(context.getSystemService(ConnectivityManager::class.java)).networkCallbacks.toList().forEach { it.onAvailable(ShadowNetwork.newInstance(7)) }

    /** The app was opened offline: the first network that comes is news, not the one it started with. */
    @Test fun theFirstNetworkAfterAnOfflineStartDropsDeadConnections() {
        Shadows.shadowOf(context.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        val g = graph(); warm(g)
        network()
        until("dropped") { http.connectionPool.connectionCount() == 0 }
    }

    /** As before: Android announces the network the app started on; nothing changed. */
    @Test fun theNetworkItStartedOnIsNotAChange() {
        val g = graph(); warm(g)
        // #203: a real network, so the listener for VPNs isn't told
        context.getSystemService(ConnectivityManager::class.java).activeNetwork!!.let { n -> g.networks!!.inUse.onAvailable(n); g.networks!!.real.onAvailable(n) }; settle(400)
        assertEquals(2, http.connectionPool.connectionCount())
        network()
        until("a change") { http.connectionPool.connectionCount() == 0 }
    }

    @Test fun afterAWhileAwayEveryIdleConnectionIsDropped() {
        val g = graph()
        val process = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry // Robolectric doesn't run what drives it on a phone
        process.currentState = Lifecycle.State.RESUMED
        until("in front") { g.foreground.value }
        warm(g)
        process.currentState = Lifecycle.State.CREATED
        until("away") { !g.foreground.value }
        ShadowLooper.idleMainLooper(25, TimeUnit.SECONDS)
        assertEquals(2, http.connectionPool.connectionCount())
        process.currentState = Lifecycle.State.RESUMED
        until("back") { g.foreground.value }
        until("all dropped") { http.connectionPool.connectionCount() == 0 }
        process.currentState = Lifecycle.State.CREATED
    }
}
