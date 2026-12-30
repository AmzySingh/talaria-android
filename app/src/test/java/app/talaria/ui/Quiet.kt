package app.talaria.ui

import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Time given to the app to do what it must not do ("nothing is sent"), or to finish what nothing on screen tells of.
 *
 * [pass] lets [ms] go by. The main thread's own clock moves twice as far, as it did in the loops this took the place of (20 ms a step, a
 * step every 10 ms), and always the whole way. Real time is cut short once nothing is left that could
 * still happen in it: see [busy] for what is looked at. While anything is, it waits as long as `Thread.sleep(ms)` would, no longer.
 * What isn't recognised counts as busy, so a mistake here costs time, not a check.
 *
 * Not for a wait that is about a longer time of the app's clock (a retry after 5 s): move that clock as far as it takes, or wait for what comes of it.
 * Nor for what runs out by real time (the wait for Undo, a card's limit, a note's week): that has to pass for real.
 */
object Quiet {
    /** What was seen going on last, during the last [pass]: for a test that says why one took so long. */
    @Volatile var seen: String? = null
        private set

    /**
     * It ends once nothing is under way for 80 ms on end, looked at at least 6 times: a wake-up between two threads takes a moment in which
     * neither is seen to work, and the system can keep back the last piece of an answer for 40 ms. [each]: run after every step of the main
     * thread's clock. It must not wait for a moment of its own in real time ("after 400 ms, let that thread go on"): nothing here can tell.
     */
    fun pass(ms: Long, each: () -> Unit = {}) {
        val main = shadowOf(Looper.getMainLooper()); seen = null
        val end = System.nanoTime() + ms * 1_000_000
        val whole = ms * 2; var moved = 0L; var goal = whole; var looks = 0; var since = 0L
        while (true) {
            val news = !main.isIdle // posted by another thread since the last look
            if (moved < goal) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); moved += 20 }
            each(); main.idle() // what the main thread left for itself (a frame posts the next one) is no news
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0 && moved >= whole) return // on a slow machine too: the clock's whole way comes first
            val goesOn = busy(end)
            if (goesOn != null) seen = goesOn
            if (news || goesOn != null) {
                goal = maxOf(goal, moved + left * 2) // what comes of it on the main thread has the rest of the pause too
                looks = 0; Thread.sleep(minOf(10, left.coerceAtLeast(0))); continue
            }
            val now = System.nanoTime(); if (looks++ == 0) since = now
            if (moved < goal) continue
            if (looks >= 6 && now - since >= 80_000_000) return
            Thread.sleep(minOf(5, left.coerceAtLeast(0)))
        }
    }

    /**
     * What could still happen before [end] ([System.nanoTime]) without the main thread, or null: a delay that is due by then, a
     * request without its answer, a thread that works, sleeps or waits for a time of its own. The stream of a running task is a request too:
     * something can come in it at any moment. A thread that waits without a time of its own is none: only another thread can wake it, and
     * that one is looked at itself, as is what is posted to the main thread.
     */
    private fun busy(end: Long): String? {
        due()?.let { (at, what) -> if (at <= end) return "delay $what" }
        val me = Thread.currentThread()
        val all = generateSequence(me.threadGroup) { it.parent }.last()
        val threads = arrayOfNulls<Thread>(all.activeCount() * 2 + 50).also { all.enumerate(it) }
        for (t in threads) {
            if (t == null || t === me || t.threadGroup.let { it == null || it === all }) continue // the group of all is the JVM's own
            // Most threads only wait to be woken, or for the next request (OkHttp gives them the request's name while they have one).
            // Asking for a stack is what costs time, so that is told without one.
            val state = t.state; val name = t.name; val request = name.startsWith("OkHttp http")
            if (state == Thread.State.WAITING && !request || state == Thread.State.TIMED_WAITING && name == "OkHttp Dispatcher") continue
            val stack = t.stackTrace; if (stack.isEmpty()) continue // it has just ended
            fun within(name: String) = stack.any { name in it.className }
            if (request) return "request $name"
            val top = stack[0]
            when (state) {
                Thread.State.RUNNABLE -> {
                    val listens = stack.take(3).any { it.className.startsWith("sun.nio.ch.") || it.className.startsWith("java.net.") || it.className == "sun.nio.fs.LinuxWatchService" }
                    if (!listens || stack.any { (it.className.startsWith("sun.nio.ch.") || it.className.startsWith("java.net.")) && "onnect" in it.methodName }) return "works $name $top"
                    if (within("okhttp3.") || within("okio.")) return "reads an answer $name" // its headers were there already
                    if (stack.any { it.methodName.startsWith("timed") } && !within("app.talaria.fake.")) return "listens for a time $name" // the fake agent waits for the next request
                }
                Thread.State.BLOCKED -> return "blocked $name $top"
                Thread.State.TIMED_WAITING -> {
                    // It has slept towards the time of a watch that was called off since, up to ten minutes: nothing is left for it to do then.
                    if (name == "talaria-read-watchdog" && watches.isEmpty()) continue
                    val whose = stack.firstOrNull { f -> JAVA.none { f.className.startsWith(it) } } // null: Java's own thread, which is idle only as one of a pool without a task
                    val idle = if (whose != null) IDLE.any { whose.className.startsWith(it) } else within("java.lang.ref.") || stack.any { it.methodName == "getTask" } && !within("ScheduledThreadPoolExecutor")
                    if (!idle) return "waits for a time $name ${whose ?: top}"
                }
                else -> {}
            }
        }
        return null
    }

    /** The files being read right now, each with the times it is given up at. */
    private val watches by lazy {
        val timer = app.talaria.attach.Reader::class.java.getDeclaredField("watchdog").apply { isAccessible = true }.get(app.talaria.attach.Reader)
        (timer as java.util.concurrent.ScheduledThreadPoolExecutor).queue
    }

    /** The libraries' own threads while they have nothing to do. Any other wait for a time may be the app's. */
    private val IDLE = listOf("kotlinx.coroutines.scheduling.CoroutineScheduler", "kotlinx.coroutines.DefaultExecutor", "okhttp3.internal.concurrent.TaskRunner", "okio.AsyncTimeout")
    private val JAVA = listOf("java.", "jdk.", "sun.")

    /** The next `delay` that isn't the main thread's (coroutines keep them in one queue): when, and whose. */
    private fun due(): Pair<Long, Any>? {
        val heap = delayed.get(executor) ?: return null
        val first = heap.javaClass.methods.first { it.name == "peek" }.invoke(heap) ?: return null
        return nanos.getLong(first) to first
    }
    private val executor: Any = Class.forName("kotlinx.coroutines.DefaultExecutor").getField("INSTANCE").get(null)
    private val delayed = Class.forName("kotlinx.coroutines.EventLoopImplBase").getDeclaredField("_delayed\$volatile").apply { isAccessible = true }
    private val nanos = Class.forName("kotlinx.coroutines.EventLoopImplBase\$DelayedTask").getField("nanoTime")
}

/** [Quiet.pass] with a screen up: it is drawn on meanwhile, unless the test holds its clock. */
fun androidx.compose.ui.test.junit4.ComposeTestRule.quiet(ms: Long) { Quiet.pass(ms) { if (mainClock.autoAdvance) mainClock.advanceTimeByFrame() }; waitForIdle() }
