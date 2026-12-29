package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.jobs.Job
import app.talaria.ui.theme.TalariaTheme
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/** A job's receipt of its last run (1.10.0, #106). */
class JobReceiptsTest : UiTest() {
    private fun job(extra: String) = Job.parse(Json.parseToJsonElement("""{"id":"0123456789ab","name":"Backups",$extra}""").jsonObject)

    @Test fun aReceiptSaysHowTheRunWentAndItsDeliveryApart() {
        val done = job(""""latest_execution":{"id":"e1","status":"completed","started_at":"2030-01-01T09:00:00Z","finished_at":"2030-01-01T09:02:14Z","delivery_outcome":"queued"}""")
        assertEquals("Finished in 2m 14s · Delivery queued", done.receipt!!.words())
        assertEquals("Failed after 40s · Delivery failed", job(""""latest_execution":{"status":"failed","started_at":"2030-01-01T09:00:00Z","finished_at":"2030-01-01T09:00:40Z","delivery_outcome":"failed"}""").receipt!!.words())
        assertEquals("held back on purpose isn't a failure", "Finished · Not delivered, on purpose", job(""""latest_execution":{"status":"completed","delivery_outcome":"suppressed"}""").receipt!!.words())
        assertEquals("a word Hermes may add later isn't guessed at", "Finished", job(""""latest_execution":{"status":"completed","delivery_outcome":"carrier_pigeon"}""").receipt!!.words())
        val live = job(""""live_execution":{"status":"running","started_at":"2030-01-01T09:00:00Z"},"latest_execution":{"status":"completed"}""")
        assertEquals("Running for 1m 5s", live.receipt!!.words(Instant.parse("2030-01-01T09:01:05Z")))
        assertNull("nothing to say", job(""""latest_execution":{"id":"x","status":"unknown"}""").receipt!!.words())
        assertNull(job(""""latest_execution":null""").receipt)
    }

    @Test fun theJobCardOpensItsLastRun() {
        local.addJob("aaaaaaaaaaa1", "Backups", extra = buildJsonObject {
            put("last_run_at", "2030-01-01T09:02:14+00:00"); put("last_status", "ok")
            put("latest_execution", buildJsonObject { put("id", "e1"); put("status", "completed"); put("started_at", "2030-01-01T09:00:00+00:00"); put("finished_at", "2030-01-01T09:02:14+00:00"); put("delivery_outcome", "delivered") })
        })
        local.addJob("aaaaaaaaaaa2", "Never ran")
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
        compose.fromListMenu("Agents")
        compose.onNodeWithTag("jobs-agent-0").performClick()
        compose.openJob("aaaaaaaaaaa1"); compose.openJob("aaaaaaaaaaa2"); until { hasTag("lastRun-aaaaaaaaaaa1") }
        assertFalse("nothing recorded, nothing offered", hasTag("lastRun-aaaaaaaaaaa2"))
        assertFalse(hasTag("receipt-aaaaaaaaaaa1"))
        compose.onNodeWithTag("lastRun-aaaaaaaaaaa1").performScrollTo().performClick()
        until { hasTag("receipt-aaaaaaaaaaa1") }
        assertTrue(has("Finished in 2m 14s · Delivered")); assertTrue(has("Started "))
    }
}
