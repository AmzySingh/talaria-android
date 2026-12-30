package app.talaria.ui

import android.os.Handler
import android.os.Looper
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** [Quiet] ends early only when nothing more can happen: each way the app can still be about to do something is waited for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class QuietTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val done = AtomicBoolean()
    @After fun tearDown() = scope.cancel()

    private fun soon(ms: Long) = assertTrue("$ms ms; going on: ${Quiet.seen}", ms < 10_000)
    private fun took(f: () -> Unit): Long { val t = System.nanoTime(); f(); return (System.nanoTime() - t) / 1_000_000 }

    @Test fun nothingGoingOnItEndsEarly() { val t = took { Quiet.pass(20_000) }; soon(t) }
    @Test fun theMainThreadsClockMovesTwiceAsFar() { scope.launch(Dispatchers.Main) { delay(39_900); done.set(true) }; val t = took { Quiet.pass(20_000) }; assertTrue(done.get()); soon(t) }
    @Test fun aDelayElsewhereIsWaitedFor() { scope.launch { delay(700); done.set(true) }; Quiet.pass(1_500); assertTrue(done.get()) }
    /** The timer that watches a file being read goes on waiting for the time of a watch that was called off: up to ten minutes, with nothing to do. */
    @Test fun theWatchOverAFileThatHasBeenReadIsNot() {
        val slow = object : java.io.InputStream() { override fun read(): Int { Thread.sleep(300); return -1 } } // the timer has begun its wait by then
        app.talaria.attach.Reader.readAll(slow)
        soon(took { Quiet.pass(20_000) })
    }
    /** A test that ends before its agent has answered leaves nothing behind. */
    @Test fun anAgentThatIsClosedIsNot() {
        FakeHermes().use { fake ->
            fake.healthDelayMs = 30_000
            OkHttpClient().newCall(Request.Builder().url(fake.baseUrl + "/health").build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) = response.close()
            })
            while (fake.requests.isEmpty()) Thread.sleep(10)
            Thread.sleep(100) // it is seen to have come in just before the agent begins to wait
        }
        soon(took { Quiet.pass(20_000) })
    }
    @Test fun oneThatIsDueLaterIsNot() { scope.launch { delay(60_000); done.set(true) }; val t = took { Quiet.pass(20_000) }; assertFalse(done.get()); soon(t) }
    /** As a screen that is drawn on for ever does: each frame asks for the next. */
    @Test fun whatTheMainThreadKeepsAskingOfItselfIsNot() {
        val main = Handler(Looper.getMainLooper()); lateinit var next: Runnable; next = Runnable { main.postDelayed(next, 16) }; next.run()
        val t = took { Quiet.pass(20_000) { main.post { } } }; main.removeCallbacks(next); soon(t)
    }
    @Test fun aSleepingThreadIsWaitedFor() { Thread { Thread.sleep(700); done.set(true) }.start(); Quiet.pass(1_500); assertTrue(done.get()) }
    @Test fun soIsOneOfAnotherGroup() { val top = generateSequence(Thread.currentThread().threadGroup) { it.parent }.last(); Thread(ThreadGroup(top, "other"), { Thread.sleep(700); done.set(true) }, "other").start(); Quiet.pass(1_500); assertTrue(done.get()) }
    @Test fun soIsOneThatRunsACoroutine() { scope.launch { Thread.sleep(700); done.set(true) }; Quiet.pass(1_500); assertTrue(done.get()) }
    @Test fun aWaitForATimeIsWaitedFor() { val never = CountDownLatch(1); Thread(java.util.concurrent.FutureTask { never.await(700, TimeUnit.MILLISECONDS); done.set(true) }).start(); Quiet.pass(1_500); assertTrue(done.get()) }
    @Test fun aSocketThatGivesUpAfterATimeIsWaitedFor() {
        java.net.ServerSocket(0).use { server -> java.net.Socket("127.0.0.1", server.localPort).use { s ->
            s.soTimeout = 700; Thread { try { s.getInputStream().read() } catch (_: IOException) { done.set(true) } }.start(); Quiet.pass(1_500); assertTrue(done.get())
        } }
    }
    @Test fun aThreadAtWorkIsWaitedFor() { Thread { val end = System.nanoTime() + 700_000_000; var n = 0L; while (System.nanoTime() < end) n++; done.set(n > 0) }.start(); Quiet.pass(1_500); assertTrue(done.get()) }
    @Test fun oneAfterAnotherOnDifferentThreads() {
        scope.launch(Dispatchers.Main) { delay(400); withContext(Dispatchers.IO) { Thread.sleep(200) }; delay(100); withContext(Dispatchers.Default) { delay(200) }; delay(100); done.set(true) }
        Quiet.pass(1_500); assertTrue(done.get())
    }
    @Test fun aRequestIsWaitedForUntilItsAnswerIsThere() {
        FakeHermes().use { fake ->
            fake.healthDelayMs = 700
            OkHttpClient().newCall(Request.Builder().url(fake.baseUrl + "/health").build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { response.use { done.set(it.isSuccessful) } }
            })
            Quiet.pass(1_500); assertTrue(done.get())
        }
    }
    /** The headers are there, and OkHttp's own thread is done with it: the words are read by another. */
    @Test fun andUntilItsLastWordIsRead() {
        java.net.ServerSocket(0).use { server ->
            Thread { server.accept().use { s -> s.getOutputStream().run { write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n".toByteArray()); flush(); letGo.await(); write("ok".toByteArray()); flush() } } }.start()
            OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { Thread { response.use { done.set(it.body.string() == "ok") } }.start() }
            })
            val at = System.nanoTime() + 400_000_000 // until then only that reader tells that something is still to come
            Quiet.pass(1_500) { if (System.nanoTime() > at) letGo.countDown() }; val was = done.get(); letGo.countDown(); assertTrue(was)
        }
    }
    private val letGo = CountDownLatch(1)
    /** The answer comes late in the pause, and what it asks of the main thread is for a moment later: the main thread's clock goes on for that. */
    @Test fun whatALateAnswerStartsOnTheMainThreadIsWaitedForToo() { Thread { Thread.sleep(600); Handler(Looper.getMainLooper()).postDelayed({ done.set(true) }, 100) }.start(); Quiet.pass(1_000); assertTrue(done.get()) }
    /** As a file that stops coming: its reader only waits, and so does what will end that. */
    @Test fun aTimerIsWaitedFor() {
        val timer = Executors.newScheduledThreadPool(1); val closed = CountDownLatch(1); Thread { closed.await(); done.set(true) }.start()
        timer.schedule({ closed.countDown() }, 700, TimeUnit.MILLISECONDS); Quiet.pass(1_500); val was = done.get(); timer.shutdownNow(); closed.countDown(); assertTrue(was)
    }
    /** Never longer than it is asked to: something that goes on for ever doesn't hold it. */
    @Test fun itIsNeverLongerThanAsked() { val stop = AtomicBoolean(); Thread { while (!stop.get()) Thread.sleep(5) }.start(); val t = took { Quiet.pass(500) }; stop.set(true); assertTrue("$t ms", t in 490..1_500) }
}
