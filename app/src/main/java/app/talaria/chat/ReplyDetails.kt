package app.talaria.chat

import app.talaria.api.Usage
import app.talaria.run.LogItem
import app.talaria.run.RunUi
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * What the "Reply details" sheet says about one reply (#102): who answered, how fast, how long, how many tokens.
 * Made when this phone sees the task end, and kept in the cache: Hermes keeps none of it per reply.
 */
@Serializable
data class ReplyDetails(
    val model: String? = null,
    val provider: String? = null,
    /** Another model answered than [asked]. */
    val fallback: Boolean = false,
    val asked: String? = null,
    val usage: Usage? = null,
    val totalMs: Long? = null,
    val firstTextMs: Long? = null,
    /** The steps' own times added up; null when a step's time isn't known. */
    val toolMs: Long? = null,
    val toolSteps: Int = 0,
    /** READ-9: how long each step took, by its id: Hermes keeps no times, so a step this phone didn't see has none. */
    val stepMs: Map<String, Long> = emptyMap(),
) {
    /** Total minus the steps: thinking, writing and waiting for the model. Unknown when a step's time is. */
    val modelMs: Long? get() = if (totalMs != null && toolMs != null) (totalMs - toolMs).takeIf { it > 0 } else null

    /** READ-9: [log] from the history with the times of its steps. An id that is there twice (some models count from 0 again) names neither. */
    fun timed(log: List<LogItem>): List<LogItem> {
        if (stepMs.isEmpty()) return log
        val once = log.groupingBy { it.id }.eachCount()
        return log.map { t -> if (t is LogItem.Tool && t.durationS == null && once[t.id] == 1) stepMs[t.id]?.let { t.copy(durationS = it / 1000.0) } ?: t else t }
    }

    /** #223: a part of a task that isn't its last has only its steps' times. */
    val says: Boolean get() = totals().isNotEmpty() || sections().isNotEmpty()

    /** READ-18: what is said first; the rest ([sections]) is under "More numbers". */
    fun totals(): List<DetailRow> = rows("Total time" to totalMs?.let(::duration), "Total tokens" to usage?.tokens?.let(::count))

    /** Rows with nothing to say (absent or zero) are left out, and so is a section left empty. */
    fun sections(): List<DetailSection> {
        val u = usage
        val t = u?.timing
        // Over several calls counts and times add up, speeds don't: the speed is the count over the time when both are given.
        val generation = rate(t?.predicted_n, t?.predicted_ms) ?: t?.predicted_per_second?.takeIf { it > 0 }
        val prompt = rate(t?.prompt_n, t?.prompt_ms) ?: t?.prompt_per_second?.takeIf { it > 0 }
        val exact = generation != null
        val estimate = if (exact) null else u?.output_tokens?.takeIf { it > 0 }?.let { out -> modelMs?.let { out * 1000.0 / it } }
        val input = u?.input_tokens ?: 0
        return listOf(
            DetailSection("Model & provider", rows(
                "Model" to model?.takeIf { it.isNotBlank() },
                "Provider" to provider?.takeIf { it.isNotBlank() },
                "Fallback" to if (fallback) asked?.let { "Yes, instead of $it" } ?: "Yes" else null,
            )),
            if (exact) DetailSection("Speed", rows(
                "Generation speed" to generation?.let(::speed),
                "Prompt processing" to prompt?.let(::speed),
                "Prompt time" to t?.prompt_ms?.let { duration(it.toLong()) },
                "Generation time" to t?.predicted_ms?.let { duration(it.toLong()) },
                "KV-cached tokens" to t?.cache_n?.let(::count),
            ))
            else DetailSection("Speed", rows("Estimated output speed" to estimate?.let { "~" + speed(it) }, "Prompt processing" to prompt?.let(::speed)),
                note = "This is an estimate: output tokens over model time. The model server didn't report its own speed."),
            DetailSection("Timing", rows(
                "Time to first text" to firstTextMs?.let(::duration),
                "Tool time" to toolMs?.let(::duration),
                "Model time" to modelMs?.let(::duration),
            )),
            DetailSection("Tokens", rows(
                "Input" to u?.input_tokens?.let(::count),
                "Output" to u?.output_tokens?.let(::count),
                "Cached input" to u?.cache_read_tokens?.takeIf { it > 0 }?.let { c -> count(c) + if (input > 0 && c <= input) " (${(c * 100.0 / input).roundToInt()}%)" else "" },
                "Cache write" to u?.cache_write_tokens?.let(::count),
                "Reasoning" to u?.reasoning_tokens?.let(::count),
            )),
            DetailSection("Other", rows(
                "API calls" to u?.api_calls?.toLong()?.let(::count),
                "Tool steps" to toolSteps.toLong().let(::count),
                "Estimated cost" to u?.cost?.takeIf { it > 0 }?.let { if (it < 0.00005) "< $0.0001" else "$" + (if (it < 1) "%.4f" else "%.2f").format(it) },
            )),
        ).filter { it.rows.isNotEmpty() }
    }

    companion object {
        /** A finished run, as this phone saw it. Null when there is nothing to say. */
        fun of(s: RunUi, footer: Footer): ReplyDetails? {
            // A helper's row isn't a step of this task's and has no time of its own.
            val tools = s.log.filterIsInstance<LogItem.Tool>().filter { !it.helper }
            val totalMs = s.endedAtMs?.let { it - s.startedAtMs }?.takeIf { it > 0 }
            // Steps at once can add up to more than the task: then their time isn't known. Nor is it for a run not seen as it happened.
            val toolMs = if (!s.unseen && tools.all { it.durationS != null }) (tools.sumOf { it.durationS ?: 0.0 } * 1000).toLong().takeIf { totalMs == null || it <= totalMs } else null
            val d = ReplyDetails(
                model = footer.model, provider = s.runtime?.provider, fallback = footer.fallback, asked = footer.answeredInstead,
                usage = s.usage,
                totalMs = totalMs,
                firstTextMs = if (s.unseen) null else s.firstTextAtMs?.let { it - (s.runStartedAtMs ?: s.startedAtMs) }?.takeIf { it >= 0 },
                toolMs = toolMs,
                toolSteps = tools.size,
                stepMs = tools.mapNotNull { t -> t.durationS?.let { t.id to (it * 1000).toLong() } }.toMap(),
            )
            return d.takeIf { it.says }
        }

        private fun rows(vararg r: Pair<String, String?>) = r.mapNotNull { (k, v) -> v?.let { DetailRow(k, it) } }
        private fun count(n: Long): String? = n.takeIf { it > 0 }?.let { "%,d".format(it) }
        private fun speed(perS: Double): String? = perS.takeIf { it > 0 }?.let { "%,.1f tok/s".format(it) }
        private fun rate(n: Long?, ms: Double?): Double? = if (n != null && n > 0 && ms != null && ms > 0) n * 1000.0 / ms else null
        private fun duration(ms: Long): String? = when {
            ms <= 0 -> null
            ms < 50 -> "< 0.1 s"
            ms < 59_950 -> "%.1f s".format(ms / 1000.0)
            else -> ((ms + 500) / 1000).let { s -> if (s < 3600) "${s / 60}m ${s % 60}s" else "${s / 3600}h ${s % 3600 / 60}m" }
        }
    }
}

data class DetailRow(val label: String, val value: String)
data class DetailSection(val title: String, val rows: List<DetailRow>, val note: String? = null)
