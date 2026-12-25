package app.talaria.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.talaria.TalariaApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * #222: Android wakes the app now and then while helpers may be at work, so that their end can be said with the app closed. One for all
 * agents, only while there is something to look at ([app.talaria.helpers.OpenHelpers]). Android forgets it when the phone restarts: opening the app sets it again.
 */
class HelperJob : JobService() {
    private var work: Job? = null

    override fun onCreate() { super.onCreate(); (application as? TalariaApp)?.graph?.wokenToCheck() }

    override fun onStartJob(params: JobParameters): Boolean {
        val graph = (application as? TalariaApp)?.graph ?: return false
        if (graph.foreground.value) return false // the chat on screen looks itself
        work = graph.scope.launch(Dispatchers.Main) { try { graph.checkHelpers() } finally { jobFinished(params, false) } }
        return true
    }

    /** Android takes its time back: what wasn't looked at waits for the next time. */
    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return false }

    companion object {
        const val ID = 222
        /** The shortest Android allows, at the end of each such time. */
        const val EVERY_MS = 15 * 60_000L
        private const val WITHIN_MS = 5 * 60_000L

        fun keep(ctx: Context, needed: Boolean) {
            val jobs = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (!needed) jobs.cancel(ID)
            // Set again it would start its wait anew.
            else if (jobs.getPendingJob(ID) == null) runCatching {
                jobs.schedule(JobInfo.Builder(ID, ComponentName(ctx, HelperJob::class.java)).setPeriodic(EVERY_MS, WITHIN_MS).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
            }
        }
    }
}
