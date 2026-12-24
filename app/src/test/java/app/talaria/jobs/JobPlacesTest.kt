package app.talaria.jobs

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** OUT-3 and OUT-8: the order of the jobs, and that it holds. */
class JobPlacesTest {
    private val t0 = Instant.parse("2030-06-10T08:00:00Z")
    private fun job(id: String, day: Int, paused: Boolean = false, status: String? = null, state: String? = null) = Job.parse(buildJsonObject {
        put("id", id); put("name", id); put("enabled", !paused); put("state", state ?: if (paused) "paused" else "scheduled"); put("next_run_at", t0.plusSeconds(day * 86_400L).toString()); status?.let { put("last_status", it) }
    })
    private fun of(agent: String, vararg jobs: Job) = ListedJob.of(agent, agent, jobs.toList())
    private fun words(p: JobPlaces.Places) = p.main.joinToString(" ") { it.job.id } + " | " + p.rest.joinToString(" ") { it.job.id }
    private val read = mapOf("a" to t0)

    @Test fun whatWentWrongFirstThenWhatRunsNextAndTheRestApart() {
        val p = JobPlaces().arrange(of("a", job("late", 5), job("soon", 1), job("off", 1, paused = true), job("over", 1, state = "completed"), job("broke", 6, status = "error"), job("offBroke", 2, paused = true, status = "error"), job("unscheduled", 9, state = "error")), read, emptySet(), 0)
        assertEquals("offBroke broke unscheduled soon late | off over", words(p))
    }

    @Test fun aPausedJobStaysUntilARefresh() {
        val p = JobPlaces(); var at = t0
        fun show(vararg j: Job, acting: Boolean = false, round: Int = 0) = words(p.arrange(of("a", *j), mapOf("a" to at), if (acting) setOf("a") else emptySet(), round))
        show(job("x", 1), job("y", 2), job("z", 3)); at = at.plusSeconds(1)
        assertEquals("x y z | ", show(job("x", 1), job("y", 2), job("z", 3))) // the answer it opened with
        assertEquals("x y z | ", show(job("x", 1), job("y", 2), job("z", 3), acting = true)); at = at.plusSeconds(1)
        assertEquals("paused", "x y z | ", show(job("x", 1, paused = true), job("y", 2), job("z", 3))); at = at.plusSeconds(60)
        assertEquals("a later answer, with a new job and one gone", "x new z | ", show(job("x", 1, paused = true), job("z", 3), job("new", 2)))
        assertEquals("the owner refreshes", "new z | x", show(job("x", 1, paused = true), job("z", 3), job("new", 2), round = 1))
        assertEquals("resumed in the group: it stays there", "new z | x", show(job("x", 1), job("z", 3), job("new", 2), round = 1, acting = true)); at = at.plusSeconds(1)
        assertEquals("new z | x", show(job("x", 1), job("z", 3), job("new", 2), round = 1))
        assertEquals("x new z | ", show(job("x", 1), job("z", 3), job("new", 2), round = 2))
    }

    /** What it opened with was from before: the answer that then comes is put in order, unless the owner has touched a job of that agent. */
    @Test fun theFirstAnswerAfterOpeningSortsAgain() {
        val old = of("a", job("x", 1), job("y", 2)); val new = of("a", job("x", 1), job("y", 2, status = "error")); val later = mapOf("a" to t0.plusSeconds(9))
        JobPlaces().let { p -> p.arrange(old, read, emptySet(), 0); assertEquals("y x | ", words(p.arrange(new, later, emptySet(), 0))) }
        JobPlaces().let { p -> p.arrange(old, read, emptySet(), 0); p.arrange(old, read, setOf("a"), 0); assertEquals("x y | ", words(p.arrange(new, later, emptySet(), 0))) }
        // Nothing read yet, then the first answer.
        JobPlaces().let { p -> p.arrange(emptyList(), mapOf("a" to null), emptySet(), 0); assertEquals("y x | ", words(p.arrange(new, later, emptySet(), 0))) }
    }

    @Test fun anotherAgentsAnswerMovesNoneOfThese() {
        val p = JobPlaces(); val a = of("a", job("a1", 1), job("a3", 3)); val b = of("b", job("b2", 2)); var at = mapOf("a" to t0, "b" to null as Instant?)
        p.arrange(a, at, emptySet(), 0); at = at + ("a" to t0.plusSeconds(1)); p.arrange(a, at, emptySet(), 0)
        val paused = of("a", job("a1", 1, paused = true), job("a3", 3))
        assertEquals("a1 a3 | ", words(p.arrange(paused, at, setOf("a"), 0)))
        assertEquals("a1 b2 a3 | ", words(p.arrange(paused + b, at + ("b" to t0.plusSeconds(5)), emptySet(), 0)))
    }

    @Test fun itOutlastsTheScreenBeingBuiltAgain() {
        val p = JobPlaces(); val on = of("a", job("x", 1), job("y", 2)); val off = of("a", job("x", 1, paused = true), job("y", 2)); val at = mapOf("a" to t0.plusSeconds(1))
        p.arrange(on, read, emptySet(), 0); p.arrange(on, at, emptySet(), 0); p.arrange(off, at, setOf("a"), 0)
        val saved = with(JobPlaces.Saver) { (object : SaverScope { override fun canBeSaved(value: Any) = true }).save(p) }!!
        assertEquals("x y | ", words(JobPlaces.Saver.restore(saved)!!.arrange(off, at, emptySet(), 0)))
        assertEquals("turned round, read again on coming back", "x y | ", words(JobPlaces.Saver.restore(saved)!!.arrange(off, mapOf("a" to t0.plusSeconds(8)), emptySet(), 0)))
    }

    /** Two under one id, or none: each is listed, once. */
    @Test fun idsSeenTwiceAreStillTwoJobs() {
        val l = of("a", job("x", 1), job("x", 2), job("", 3)); assertEquals(3, l.map { it.key }.toSet().size)
        assertEquals(3, JobPlaces().arrange(l, read, emptySet(), 0).main.size)
    }
}
