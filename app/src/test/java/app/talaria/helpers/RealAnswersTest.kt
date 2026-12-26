package app.talaria.helpers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.talaria.api.HermesClient
import app.talaria.api.HermesJson
import app.talaria.data.AppStore
import app.talaria.history.HelperRows
import app.talaria.history.Transcript
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #222: what stock Hermes 1.0.0, 1.0.8 (24 Dec 2026) and 1.1.1 (26 Dec 2026) really answered to the app's own requests (a closed box without a network, a scripted model), played
 * back: a helper waits for a copy. It ends well, the copy fails, Hermes is killed meanwhile, or the chat is busy for six minutes and never gets the report.
 */
class RealAnswersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() = scope.cancel()

    private inner class Played(version: String, what: String) {
        private val all = HermesJson.parseToJsonElement(javaClass.getResource("/helpers/$version-$what.json")!!.readText()).jsonObject
        private val looks = all["looks"]!!.jsonArray.map { it.jsonObject }
        val chat = all["chat"]!!.jsonPrimitive.content
        @Volatile private var i = 0
        private fun answers() = looks[i]["answers"]!!.jsonArray.map { it.jsonObject }
        private val http = OkHttpClient.Builder().addInterceptor { c ->
            val asked = c.request().url
            val a = answers().firstOrNull { (it["path"]!!.jsonPrimitive.content).let { p -> ("http://x$p").toHttpUrl().let { u -> u.encodedPath == asked.encodedPath && u.queryParameter("limit") == asked.queryParameter("limit") && u.queryParameter("source") == asked.queryParameter("source") } } }
                ?: throw AssertionError("never asked of the real one: $asked")
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(a["code"]!!.jsonPrimitive.int).message("").body((a["body"] as JsonObject).toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = HermesClient("http://real".toHttpUrl(), { "k" }, http)
        val watch = HelperWatch({ client }) { (looks[i]["at"]!!.jsonPrimitive.double * 1000).toLong() }
        val said = java.util.Collections.synchronizedList(ArrayList<Pair<StepEnd, String?>>())
        val open = OpenHelpers(AppStore(PreferenceDataStoreFactory.create(scope = scope) { java.io.File(tmp.root, "$version-$what.preferences_pb") }, app.talaria.data.SoftCipher()), scope, { client }, watch, { true }, { false }) { _, end, words -> said += end to words }
        fun at(label: String) { i = looks.indexOfFirst { it["label"]!!.jsonPrimitive.content == label }.also { check(it >= 0) { label } } }

        suspend fun rows() = client.messages(chat, 100).data
        /** One look by the chat on screen, and one with the app closed. */
        suspend fun look(): Helpers { val r = rows(); assertTrue(watch.look("a", chat, HelperRows.sent(r).filterNot { it.over(HelperRows.ended(r)) }, HelperRows.ended(r))); return watch.seen("a", chat).value }
        suspend fun turns() = rows().let { r -> LateReports.into(Transcript.turns(r), HelperRows.sent(r).filterNot { it.over(HelperRows.ended(r)) }, look()) { watch.lastRow("a", chat, it) } }

        /** The reply has ended: one helper, at work, and nothing is said yet. */
        suspend fun sent() {
            at("sent"); val step = HelperRows.sent(rows()).single(); assertEquals(listOf("Wait for the copy until it ends, then report"), step.goals.map { it.substringBefore(" @@") })
            assertEquals(listOf(HelperState.Working), look().all.map { it.state })
            open.ended("a", chat, listOf(step)); withTimeout(10_000) { while (open.open.singleOrNull()?.helpers?.size != 1) delay(10) }
            open.check(); assertEquals(emptyList<Any>(), said)
        }
    }
    private fun each(what: String, versions: List<String> = listOf("v100", "v108", "v111"), test: suspend Played.() -> Unit) = runBlocking { for (v in versions) try { Played(v, what).run { sent(); test() } } catch (e: AssertionError) { throw AssertionError("$v: ${e.message}", e) } }

    @Test fun itEndsWell() = each("ends") {
        at("over"); open.check(); assertEquals(listOf<Any>(StepEnd.Reported to "All 4,210 photos are copied."), said)
        val t = turns().last(); assertTrue(t.report != null && !t.fetched && !t.lost); assertEquals("All 4,210 photos are copied.", t.result)
        open.check(); assertEquals("once", 1, said.size)
    }

    /** The helper did its work: it reports that the copy failed. Nothing says "finished" but its words. */
    @Test fun theCopyFails() = each("fails") {
        at("over"); open.check(); assertEquals(listOf<Any>(StepEnd.Reported to "The copy stopped: the disk is full. 12 photos are missing."), said)
        assertEquals("The copy stopped: the disk is full. 12 photos are missing.", turns().last().result)
    }

    @Test fun hermesIsKilledMeanwhile() = each("restart") {
        at("up"); open.check(); assertEquals("one look isn't enough", emptyList<Any>(), said)
        at("later"); open.check(); assertEquals(listOf<Any>(StepEnd.Stopped to null), said)
        val t = turns().last(); assertTrue("no report", t.lost); assertFalse(t.result, "/" in t.result || "---" in t.result); assertEquals(listOf(HelperState.Restarted), look().all.map { it.state })
    }

    /** Not recorded on 1.0.0; that 1.0.0 drops it the same way is in the proof (its machine stalled when this was to be recorded). */
    @Test fun theChatIsBusyForSixMinutes() = each("busy", listOf("v108", "v111")) {
        at("ended, chat busy"); open.check(); assertEquals(listOf<Any>(StepEnd.Reported to "All 4,210 photos are copied."), said); assertNull("too soon to stand in for the chat's own row", turns().firstOrNull { it.fetched })
        at("chat free again"); assertTrue("Hermes never put it there", HelperRows.ended(rows()).isEmpty())
        val t = turns().single { it.fetched }; assertEquals("All 4,210 photos are copied.", t.result); open.check(); assertEquals(1, said.size)
    }

    /** From 1.1.0 on Hermes writes under a report which checks the helper ran and which files it changed, for the model. */
    @Test fun itRanATestAndChangedFiles() = each("checks", listOf("v111")) {
        at("over"); assertTrue("Hermes did write it", rows().last { it.role == "user" }.text.let { "\nChecks it ran — " in it && "\nFiles it changed (2) under /srv/" in it })
        open.check(); assertEquals(listOf<Any>(StepEnd.Reported to "I fixed the notes and the test passes."), said)
        assertEquals("I fixed the notes and the test passes.", turns().last { it.report != null }.result)
    }

    /** One of three fails before the others: said at once, and the step goes on until all have ended. */
    @Test fun oneOfThreeFailsEarly() = runBlocking {
        Played("v111", "three").run {
            at("one failed"); assertEquals(emptySet<String>(), HelperRows.ended(rows()))
            at("over"); assertEquals(HelperRows.sent(rows()).map { it.id }.toSet(), HelperRows.ended(rows()))
            val r = turns().last { it.report != null }.result
            assertTrue(r, r.startsWith("1 of 3 · Goal A @@waits@@\n\nAll 4,210 photos are copied.\n\n2 of 3 · Goal B @@bad@@ · Didn't finish\n\nHTTP 400: ") && r.endsWith("3 of 3 · Goal C @@long@@\n\nRESULT C")); assertFalse(r, "/srv/" in r)
        }
    }

    /** The agent asked Hermes to stop the rest once one fails. */
    @Test fun oneFailsAndTheRestIsStopped() = runBlocking {
        Played("v111", "failfast").run {
            at("over"); assertEquals(HelperRows.sent(rows()).map { it.id }.toSet(), HelperRows.ended(rows()))
            val r = turns().last { it.report != null }.result
            assertTrue(r, r.startsWith("1 of 2 · Goal B @@bad@@ · Didn't finish") && "\n\n2 of 2 · Goal A @@waits@@ · Didn't finish\n\nNot started: task 1 in this group failed" in r); assertFalse(r, "/srv/" in r)
        }
    }
}
