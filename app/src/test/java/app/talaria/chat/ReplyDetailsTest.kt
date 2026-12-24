package app.talaria.chat

import app.talaria.api.HermesJson
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import app.talaria.api.Usage
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunReducer
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.2 (#102): what a reply's details sheet shows, and where each number comes from. */
class ReplyDetailsTest {
    @org.junit.Before fun english() { java.util.Locale.setDefault(java.util.Locale.US) } // the numbers follow the phone's language
    private val timings = """{"prompt_n":1240,"prompt_ms":620.5,"prompt_per_second":1998.4,"predicted_n":312,"predicted_ms":4810.2,"predicted_per_second":64.86,"cache_n":11500,"new_thing":1}"""
    private fun completed(usage: String) = RunEvent.parse("""{"event":"run.completed","seq":9,"output":"ok","usage":$usage,"runtime":{"provider":"llama","model":"qwen3-32b"}}""").second as RunEvent.Terminal

    @Test fun theUsageIsReadWithItsTimings() {
        val u = completed("""{"input_tokens":12400,"output_tokens":312,"total_tokens":12712,"cache_read_tokens":11500,"cache_write_tokens":40,"reasoning_tokens":90,"api_calls":3,"estimated_cost_usd":0.012,"timings":$timings,"future":{"a":1}}""").usage!!
        assertEquals(90L, u.reasoning_tokens); assertEquals(3, u.api_calls); assertEquals(11500L, u.cache_read_tokens); assertEquals(40L, u.cache_write_tokens)
        assertEquals(0.012, u.cost!!, 1e-9)
        val t = u.timing!!
        assertEquals(1240L, t.prompt_n); assertEquals(620.5, t.prompt_ms!!, 1e-9); assertEquals(1998.4, t.prompt_per_second!!, 1e-9)
        assertEquals(312L, t.predicted_n); assertEquals(4810.2, t.predicted_ms!!, 1e-9); assertEquals(64.86, t.predicted_per_second!!, 1e-9); assertEquals(11500L, t.cache_n)
        // The run's status says the same.
        val st = HermesJson.decodeFromString(RunStatus.serializer(), """{"status":"completed","usage":{"input_tokens":5,"output_tokens":7,"api_calls":2,"timings":$timings}}""")
        assertEquals(64.86, st.usage!!.timing!!.predicted_per_second!!, 1e-9); assertEquals(2, st.usage!!.api_calls)
    }

    @Test fun withoutTimingsOrWithOddOnesTheTokensStillCount() {
        val plain = completed("""{"input_tokens":30000,"output_tokens":11000,"total_tokens":41000}""").usage!!
        assertNull(plain.timing); assertNull(plain.reasoning_tokens); assertNull(plain.api_calls); assertEquals(41000L, plain.tokens)
        val odd = completed("""{"input_tokens":30000,"output_tokens":11000,"timings":"soon"}""").usage!!
        assertNull(odd.timing); assertEquals(41000L, odd.tokens)
    }

    @Test fun theRunMeasuresTimeToFirstText() {
        val base = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 1_000)
        fun RunUi.ev(json: String, now: Long): RunUi { val (seq, e) = RunEvent.parse(json, now); return RunReducer.apply(this, seq, e, now) }
        val s = base.ev("""{"event":"message.delta","delta":"Hel","seq":0}""", 3_500).ev("""{"event":"message.delta","delta":"lo","seq":1}""", 4_000)
        assertEquals(3_500L, s.firstTextAtMs) // the first text, not the last
        // Hermes's runs stream may send run.started: then it is the start.
        val started = base.ev("""{"event":"run.started","seq":0}""", 1_400).ev("""{"event":"message.delta","delta":"x","seq":1}""", 2_000)
        assertEquals(1_400L, started.runStartedAtMs)
        assertEquals(600L, ReplyDetails.of(started.copy(endedAtMs = 5_000), Footer(null, false, null, null))!!.firstTextMs)
        assertEquals(2_500L, ReplyDetails.of(s.copy(endedAtMs = 5_000), Footer(null, false, null, null))!!.firstTextMs)
    }

    private fun run(usage: Usage?, tools: List<Double?> = emptyList()) = RunUi(
        "l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Done, outcome = RunPhase.Done, startedAtMs = 0, endedAtMs = 20_000, firstTextAtMs = 1_500, usage = usage,
        log = tools.mapIndexed { i, d -> LogItem.Tool("t$i", "terminal", "ls", StepStatus.Ok, durationS = d) },
    )
    private val footer = Footer("vendor/qwen3-32b", fallback = true, tokens = null, cost = null, answeredInstead = "vendor/big-model")
    private fun total(d: ReplyDetails, label: String) = d.totals().singleOrNull { it.label == label }?.value
    private fun rows(d: ReplyDetails) = d.sections().associate { s -> s.title to s.rows.associate { it.label to it.value } }

    @Test fun withTimingsTheSpeedIsExact() {
        val u = completed("""{"input_tokens":12400,"output_tokens":312,"cache_read_tokens":11500,"timings":$timings}""").usage
        val d = ReplyDetails.of(run(u, listOf(2.0, 3.0)).copy(runtime = app.talaria.api.Runtime(provider = "llama")), footer)!!
        val speed = rows(d)["Speed"]!!
        assertEquals("64.9 tok/s", speed["Generation speed"]); assertEquals("1,998.4 tok/s", speed["Prompt processing"])
        assertEquals("0.6 s", speed["Prompt time"]); assertEquals("4.8 s", speed["Generation time"]); assertEquals("11,500", speed["KV-cached tokens"])
        assertTrue(speed.keys.none { "Estimated" in it })
        assertNull(d.sections().first { it.title == "Speed" }.note)
        val model = rows(d)["Model & provider"]!!
        assertEquals("vendor/qwen3-32b", model["Model"]); assertEquals("llama", model["Provider"]); assertEquals("Yes, instead of vendor/big-model", model["Fallback"])
        val timing = rows(d)["Timing"]!!
        assertEquals("20.0 s", total(d, "Total time")); assertEquals("1.5 s", timing["Time to first text"]); assertEquals("5.0 s", timing["Tool time"]); assertEquals("15.0 s", timing["Model time"])
        assertEquals("11,500 (93%)", rows(d)["Tokens"]!!["Cached input"])
        assertEquals("2", rows(d)["Other"]!!["Tool steps"])
    }

    @Test fun withoutTimingsTheSpeedIsAnEstimate() {
        val d = ReplyDetails.of(run(Usage(input_tokens = 30000, output_tokens = 300), listOf(5.0)), footer)!!
        val speed = d.sections().first { it.title == "Speed" }
        assertEquals(listOf("Estimated output speed" to "~20.0 tok/s"), speed.rows.map { it.label to it.value }) // 300 tokens over 15 s of model time
        assertTrue(speed.note!!.contains("estimate", ignoreCase = true))
        // Steps whose time isn't known: no model time, so no estimate either.
        val unknown = ReplyDetails.of(run(Usage(input_tokens = 30000, output_tokens = 300), listOf(null)), footer)!!
        assertTrue(unknown.sections().none { it.title == "Speed" })
        assertNull(rows(unknown)["Timing"]!!["Model time"])
    }

    @Test fun absentOrZeroRowsAreHidden() {
        val d = ReplyDetails.of(run(Usage(input_tokens = 0, output_tokens = 120, cache_read_tokens = 0, cache_write_tokens = 0, reasoning_tokens = 0, api_calls = 0, cost_usd = 0.0)), Footer("m", false, null, null))!!
        val r = rows(d)
        assertEquals(mapOf("Model" to "m"), r["Model & provider"])
        assertEquals(mapOf("Output" to "120"), r["Tokens"]); assertEquals("120", total(d, "Total tokens"))
        assertNull(r["Other"]) // no API calls, no steps, no cost: no section
        assertNull(r["Timing"]!!["Tool time"])
        assertTrue(d.sections().all { it.rows.isNotEmpty() })
        assertEquals("$0.0123", rows(ReplyDetails.of(run(Usage(cost_usd = 0.0123, api_calls = 2)), Footer(null, false, null, null))!!)["Other"]!!["Estimated cost"])
    }

    @Test fun nothingToSayIsNoDetails() {
        assertNull(ReplyDetails.of(RunUi("l", "a", "s", userText = "hi"), Footer(null, false, null, null)))
    }

    /** Replayed after a restart, or followed by polling: the times it was seen at aren't when things happened. */
    @Test fun aRunNotSeenAsItHappenedHasNoStepOrFirstTextTimes() {
        val u = Usage(input_tokens = 3000, output_tokens = 300)
        val replayed = run(u, listOf(2.0)).copy(unseen = true)
        val d = ReplyDetails.of(replayed, footer)!!
        assertEquals("20.0 s", total(d, "Total time")); assertNull("no time to first text, nor of the tools or the model", rows(d)["Timing"])
        // Polling until the end counts too, though the end clears it.
        val base = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 1_000, polling = true)
        val (seq, e) = RunEvent.parse("""{"event":"run.completed","seq":3,"output":"ok"}""", 9_000)
        val done = RunReducer.apply(base, seq, e, 9_000)
        assertTrue(!done.polling); assertTrue(done.unseen)
    }

    /** Steps at once, or a helper's: added up they can be more than the task. Then neither tool nor model time is known. */
    @Test fun stepsLongerThanTheTaskHideToolAndModelTime() {
        val r = rows(ReplyDetails.of(run(Usage(input_tokens = 3000, output_tokens = 300), listOf(15.0, 12.0)), footer)!!)
        assertNull(r["Timing"]!!["Tool time"]); assertNull(r["Timing"]!!["Model time"]); assertNull(r["Speed"])
        // A helper's row has no time of its own and isn't a step of this task's.
        val helper = run(Usage(output_tokens = 300), listOf(5.0)).let { it.copy(log = it.log + LogItem.Tool("h", "delegate", "helper", StepStatus.Ok, helper = true)) }
        assertEquals("5.0 s", rows(ReplyDetails.of(helper, footer)!!)["Timing"]!!["Tool time"])
    }

    /** Over several calls the counts and times add up; speeds don't. The speed is worked out from them. */
    @Test fun theSpeedIsCountOverTime() {
        val summed = """{"prompt_n":2000,"prompt_ms":1000,"prompt_per_second":6000,"predicted_n":300,"predicted_ms":5000,"predicted_per_second":180}"""
        val speed = rows(ReplyDetails.of(run(completed("""{"output_tokens":300,"timings":$summed}""").usage), footer)!!)["Speed"]!!
        assertEquals("60.0 tok/s", speed["Generation speed"]); assertEquals("2,000.0 tok/s", speed["Prompt processing"])
        // Only the speeds given: they are used.
        val only = rows(ReplyDetails.of(run(completed("""{"output_tokens":300,"timings":{"predicted_per_second":64.86}}""").usage), footer)!!)["Speed"]!!
        assertEquals("64.9 tok/s", only["Generation speed"])
        // One odd field: the others still count.
        val odd = completed("""{"output_tokens":300,"timings":{"predicted_per_second":64.86,"prompt_n":"n/a"}}""").usage!!
        assertEquals(64.86, odd.timing!!.predicted_per_second!!, 1e-9); assertNull(odd.timing!!.prompt_n)
        // Only the prompt's speed: the output speed is still estimated.
        val promptOnly = rows(ReplyDetails.of(run(completed("""{"output_tokens":300,"timings":{"prompt_per_second":1998.4}}""").usage, listOf(5.0)), footer)!!)["Speed"]!!
        assertEquals("~20.0 tok/s", promptOnly["Estimated output speed"]); assertEquals("1,998.4 tok/s", promptOnly["Prompt processing"])
    }

    @Test fun smallNumbersAreNotShownAsNothing() {
        assertEquals("< $0.0001", rows(ReplyDetails.of(run(Usage(cost_usd = 0.00002)), footer)!!)["Other"]!!["Estimated cost"])
        fun total(ms: Long) = total(ReplyDetails.of(run(Usage(output_tokens = 1)).copy(endedAtMs = ms), footer)!!, "Total time")
        assertEquals("1m 0s", total(59_960)); assertEquals("2h 4m", total(7_443_000)); assertEquals("59.9 s", total(59_940)); assertEquals("< 0.1 s", total(20))
        // Cached more than the input (a provider counting only the uncached input): no share then.
        assertEquals("11,500", rows(ReplyDetails.of(run(Usage(input_tokens = 200, cache_read_tokens = 11_500)), footer)!!)["Tokens"]!!["Cached input"])
    }

    /** READ-9: each step's time by its id, from a log that has none; an id that is there twice names neither step. */
    @Test fun theStepTimesAreKeptByStep() {
        val d = ReplyDetails.of(run(null, listOf(1.5, null, 400.0)), footer)!!
        assertEquals(mapOf("t0" to 1_500L, "t2" to 400_000L), d.stepMs)
        val log = listOf("t0", "t1", "t2", "x").map { LogItem.Tool(it, "terminal", "ls", StepStatus.Ok) } + LogItem.Note("n", "Hm")
        assertEquals(listOf(1.5, null, 400.0, null), d.timed(log).filterIsInstance<LogItem.Tool>().map { it.durationS })
        assertEquals(listOf(null, null), d.timed(listOf(log[0], log[0])).map { (it as LogItem.Tool).durationS })
        assertEquals("one that has its time keeps it", 9.0, (d.timed(listOf((log[0] as LogItem.Tool).copy(durationS = 9.0))).single() as LogItem.Tool).durationS)
    }

    /** Details an older app saved are read, and an older app reads these: what it doesn't know is left alone. */
    @Test fun olderDetailsStillLoad() {
        val old = HermesJson.decodeFromString(ReplyDetails.serializer(), """{"model":"m","totalMs":20000,"toolSteps":2}""")
        assertEquals(emptyMap<String, Long>(), old.stepMs); assertEquals("20.0 s", total(old, "Total time"))
        assertEquals(ReplyDetails(model = "m", stepMs = mapOf("c1" to 1_500L)), HermesJson.decodeFromString(ReplyDetails.serializer(), """{"model":"m","stepMs":{"c1":1500},"later":{"a":1}}"""))
        assertTrue("nothing new is written for a reply without steps", "stepMs" !in HermesJson.encodeToString(ReplyDetails.serializer(), old))
    }
}
