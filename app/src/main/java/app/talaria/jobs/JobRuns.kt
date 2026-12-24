package app.talaria.jobs

import app.talaria.data.AppStore

/**
 * The record of Run now requests that may have left the phone: one per address and job, for
 * the whole app and across restarts. Time is the time since the phone started, which nobody can set. A record from
 * before the phone was restarted counts as new at the first look: held a little too long, never too short.
 */
class JobRuns(private val store: AppStore, private val elapsed: () -> Long, private val boot: String) {
    private class Open(val at: Long, val mark: String)

    /** "when boot mark". Anything else throws. */
    private fun open(all: MutableMap<String, String>): MutableMap<String, Open> {
        val now = elapsed()
        val out = HashMap<String, Open>()
        for ((k, v) in all) {
            val (at, b, mark) = v.split(' ').also { require(it.size == 3) }
            val t = at.toLong().takeIf { b == boot && it <= now } ?: now
            if (now - t < JobsModel.HOLD_MS) out[k] = Open(t, mark)
        }
        return out
    }

    private fun MutableMap<String, String>.put(all: Map<String, Open>) { clear(); all.forEach { (k, o) -> this[k] = "${o.at} $boot ${o.mark}" } }

    fun at(address: String) = object : RunIntents {
        private fun key(job: String) = "$address|$job"
        override suspend fun load(): Map<String, Long> = store.editJobRuns { all ->
            val now = elapsed()
            open(all).also { all.put(it) }.filterKeys { it.startsWith("$address|") }.map { (k, o) -> k.removePrefix("$address|") to o.at + JobsModel.HOLD_MS - now }.toMap()
        }

        override suspend fun reserve(jobId: String): String? = store.editJobRuns { all ->
            val now = open(all)
            val won = key(jobId) !in now
            val mine = Open(elapsed(), java.util.UUID.randomUUID().toString())
            if (won) now[key(jobId)] = mine
            all.put(now)
            mine.mark.takeIf { won }
        }

        override suspend fun clear(jobId: String, mark: String) = store.editJobRuns { all ->
            val now = open(all)
            if (now[key(jobId)]?.mark == mark) now.remove(key(jobId))
            all.put(now)
        }
    }
}
