package app.talaria.jobs

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import java.time.Instant

/** One job in the list, with whose it is. [key]: its own, also when an agent sends an id twice or none at all. */
class ListedJob(val agentId: String, val agentName: String, val job: Job, val key: String) {
    companion object {
        fun of(agentId: String, agentName: String, jobs: List<Job>): List<ListedJob> {
            val once = jobs.groupingBy { it.id }.eachCount()
            return jobs.mapIndexed { i, j -> ListedJob(agentId, agentName, j, if (j.id.isNotBlank() && once[j.id] == 1) "$agentId:${j.id}" else "$agentId@$i") }
        }
    }
}

/**
 * OUT-3 and OUT-8: where each job is in the list. What went wrong first, then what runs next; paused and finished ones in a
 * group of their own ([rest]). Sorted when the screen opens and again on a refresh, each agent as its answer comes. In
 * between every job keeps its place, whatever is done to it, so Resume is where Pause was. A job that is new since takes the
 * place it would have. Kept with the screen, not with the drawing of it.
 */
class JobPlaces private constructor(private val main: MutableList<String>, private val rest: MutableList<String>, private val waiting: MutableSet<String>, private val read: MutableMap<String, String>, private var round: Int?) {
    constructor() : this(mutableListOf(), mutableListOf(), mutableSetOf(), mutableMapOf(), null)

    /** [rest] can hold a job that has been resumed since: it stays there, but isn't to be hidden with the group. */
    class Places(val main: List<ListedJob>, val rest: List<ListedJob>)

    /**
     * [readAt]: by agent, when its list was read; [acting]: agents the owner has something on its way to: their lists aren't
     * sorted under the finger. [round] goes up with every refresh the owner asks for.
     */
    fun arrange(all: List<ListedJob>, readAt: Map<String, Instant?>, acting: Set<String>, round: Int): Places {
        if (round != this.round) { this.round = round; main.clear(); rest.clear(); read.clear(); waiting.clear() }
        waiting -= acting
        for ((agent, at) in readAt) {
            val stamp = at?.toString().orEmpty(); val before = read.put(agent, stamp)
            if (before == null) { if (agent !in acting) waiting += agent } // just opened, or a refresh: what is shown now is from before
            else if (before != stamp && waiting.remove(agent)) { val its = all.filter { it.agentId == agent }.mapTo(HashSet()) { it.key }; main -= its; rest -= its }
        }
        val by = all.associateBy { it.key }
        main.retainAll(by.keys); rest.retainAll(by.keys)
        val placed = (main + rest).toHashSet()
        for (e in all.sortedWith(ORDER)) {
            if (!placed.add(e.key)) continue
            val into = if (e.job.quiet) rest else main
            // before the first that comes later, leaving out those held where they no longer belong
            val at = into.indexOfFirst { k -> by.getValue(k).let { it.job.quiet == e.job.quiet && ORDER.compare(e, it) < 0 } }
            into.add(if (at < 0) into.size else at, e.key)
        }
        return Places(main.map(by::getValue), rest.map(by::getValue))
    }

    companion object {
        private val ORDER = compareBy<ListedJob>({ if (it.job.bad) 0 else if (it.job.finished) 3 else if (it.job.paused) 2 else 1 },
            { it.job.nextRun ?: Instant.MAX }, { it.agentName.lowercase() }, { it.job.name.lowercase() })

        val Saver: Saver<JobPlaces, Any> = listSaver<JobPlaces, ArrayList<String>>(
            save = { p -> listOf(ArrayList(p.main), ArrayList(p.rest), ArrayList(p.waiting), ArrayList(p.read.flatMap { listOf(it.key, it.value) }), arrayListOf(p.round?.toString().orEmpty())) },
            restore = { l -> JobPlaces(l[0].toMutableList(), l[1].toMutableList(), l[2].toMutableSet(), l[3].chunked(2).associateTo(LinkedHashMap()) { it[0] to it[1] }, l[4][0].toIntOrNull()) })
    }
}
