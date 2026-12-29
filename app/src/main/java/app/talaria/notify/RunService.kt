package app.talaria.notify

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.talaria.TalariaApp
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Foreground service (type dataSync) that keeps task streams attached while Talaria is in the
 * background (§8). It runs only while at least one task is live and stops itself when none is.
 */
class RunService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    @Volatile private var lastStartId = 0
    /** Bumped by every start, so the decision to stop is re-taken after a late start. */
    private val starts = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var seenChange = 0
    // The ongoing notice belongs to the running foreground service; without permission Android just doesn't show it (and runCatching takes any refusal).
    @android.annotation.SuppressLint("MissingPermission")
    private val poster = OngoingPoster { w -> runCatching { androidx.core.app.NotificationManagerCompat.from(this).notify(Notifier.ONGOING_ID, Notifier.ongoing(this, w)) } }

    override fun onCreate() {
        super.onCreate()
        val graph = (application as TalariaApp).graph
        scope.launch {
            kotlinx.coroutines.flow.combine(graph.runs.states, starts, graph.noticesChanged) { s, _, changed -> if (changed != seenChange) { seenChange = changed; poster.repost(graph.working()) }; s }.collectLatest { states ->
                // Pending work includes a run that is finishing (history reload) and one being sent (a queued
                // follow-up): stopping in between could leave the next task without the service.
                // Parked (gave up for now) and "agent restarted" runs need the user, not a service.
                if (states.none(::pending)) {
                    delay(STOP_GRACE_MS) // a queued run is registered right after the previous one settles
                    if (graph.runs.states.value.none(::pending)) {
                        // Only stop if no newer start arrived meanwhile (a new task re-started us).
                        if (stopSelfResult(lastStartId)) graph.keepAlive.value = false
                    }
                } else poster.update(graph.working()) // posts only when what it shows changes: also a step or Stop that is over
            }
        }
    }

    private fun startAsForeground(w: Notifier.Working) {
        val n = Notifier.ongoing(this, w)
        ServiceCompat.startForeground(this, Notifier.ONGOING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    /** Every start (also one that arrives while a stop is pending) must go foreground again. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val graph = (application as TalariaApp).graph
        // Android 14/15 can refuse (quota used, started from the background): run without the service then.
        val w = graph.working()
        if (runCatching { startAsForeground(w) }.isFailure) { graph.serviceGone(); stopSelf(startId); return START_NOT_STICKY }
        poster.posted(w) // startForeground posted it
        graph.keepAlive.value = true
        starts.value += 1
        return START_NOT_STICKY
    }

    /** Android 15 caps dataSync services; when the system times us out, stop cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as TalariaApp).graph.serviceGone()
        stopSelf()
    }

    override fun onDestroy() {
        (application as TalariaApp).graph.keepAlive.value = false
        scope.cancel()
        // Android takes the notice away only if the service went foreground: refused that, or timed out, one posted here would stay, its clock running.
        runCatching { androidx.core.app.NotificationManagerCompat.from(this).cancel(Notifier.ONGOING_ID) }
        super.onDestroy()
    }

    companion object {
        const val STOP_GRACE_MS = 3_000L

        /** False: Android refused to start it (from the background, its quota used). */
        fun start(ctx: Context): Boolean = runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, RunService::class.java)) }.isSuccess
    }
}

/**
 * Start the service that keeps tasks followed: as soon as a send begins, also just after the app has left the screen (a send
 * held for undo goes then). Not again after Android refused it or timed it out ([refused]): every word a task streams would ask.
 */
internal fun startsService(states: List<RunUi>, keepAlive: Boolean, refused: Boolean): Boolean =
    !refused && !keepAlive && states.any(::pending)

/** Something the service runs for: being sent, at work, or its reply being fetched. */
internal fun pending(s: RunUi) = !s.synced && !s.sendFailed && !s.parked && s.phase != RunPhase.Unknown
