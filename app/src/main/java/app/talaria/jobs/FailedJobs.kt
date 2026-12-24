package app.talaria.jobs

import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import app.talaria.data.JobLook
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import java.io.IOException

/**
 * OUT-2: how many scheduled jobs' last runs failed that the owner hasn't seen on Scheduled yet. Asked of an agent only when
 * the owner opens the app or pulls the list down, and at most once in [EVERY_MS]: the turn is written down before the
 * request goes, so nothing (a restart, two looks at once, storage that is full) can make it two. Never while the app is
 * away or locked ([may]). An agent that doesn't answer, or storage that can't be read, says nothing.
 */
class FailedJobs(
    private val store: AppStore, private val agents: StateFlow<List<AgentConfig>>, private val clients: (String) -> HermesClient?, private val may: () -> Boolean,
    private val elapsed: () -> Long, private val boot: String, private val wall: () -> Long = System::currentTimeMillis,
) {
    /** By agent, the jobs whose failed last run is news. An answer from an address the agent had before counts for nothing. */
    val count: Flow<Int> = combine(store.jobLooks, agents) { looks, l -> l.sumOf { a -> looks[a.id]?.takeIf { it.address == a.baseUrl }?.let { (it.failed - it.seen).size } ?: 0 } }

    suspend fun look() { coroutineScope { agents.value.map { a -> async { look(a) } }.awaitAll() } }

    private suspend fun look(a: AgentConfig) {
        if (!may()) return
        val client = clients(a.id) ?: return
        try {
            val mine = store.editJobLook(a.id) { old ->
                if (old != null && recent(old)) null else (old?.takeIf { it.address == a.baseUrl } ?: blank(a)).copy(at = elapsed(), boot = boot, wall = wall())
            }
            if (!mine || !may()) return
            val failed = client.jobs().map(Job::parse).mapNotNull(::failure).toSet()
            store.editJobLook(a.id) { l -> l?.takeIf { it.address == a.baseUrl }?.let { it.copy(failed = failed, seen = it.seen intersect failed) } }
        } catch (_: ApiException) { } catch (_: IOException) { }
    }

    /** By the clock nobody can set while the phone stays on; after a restart by the phone's own. */
    private fun recent(l: JobLook): Boolean = if (l.boot == boot && l.at <= elapsed()) elapsed() - l.at < EVERY_MS else kotlin.math.abs(wall() - l.wall) < EVERY_MS

    private fun blank(a: AgentConfig) = JobLook(0, "", 0, a.baseUrl)

    /** Scheduled was opened on these agents: what is known to have failed has been seen. */
    suspend fun opened(agentIds: List<String>) = quietly { for (id in agentIds) store.editJobLook(id) { l -> l?.let { it.copy(seen = it.seen + it.failed) } } }

    /** Scheduled shows [jobs] of this agent: the failures among them have been seen, whatever a look finds later. */
    suspend fun shown(agentId: String, jobs: List<Job>) = quietly {
        val a = agents.value.firstOrNull { it.id == agentId } ?: return@quietly
        val failed = jobs.mapNotNull(::failure).toSet()
        store.editJobLook(a.id) { l -> (l?.takeIf { it.address == a.baseUrl } ?: blank(a).takeIf { failed.isNotEmpty() })?.let { it.copy(seen = it.seen + failed) } }
    }

    private suspend fun quietly(work: suspend () -> Unit) { try { work() } catch (_: IOException) { } }

    companion object {
        const val EVERY_MS = 30 * 60_000L

        /** That very run of the job, if it failed: a result that only couldn't be delivered, or a stopped run, isn't one. */
        fun failure(j: Job): String? = j.failure
    }
}
