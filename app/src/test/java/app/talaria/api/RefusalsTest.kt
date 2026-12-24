package app.talaria.api

import app.talaria.api.ApiException.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

/** docs/SENDING.md, word for word: what proves that a request wasn't carried out. Anything that isn't in the list may have been. */
class RefusalsTest {
    private val statuses = listOf(200, 202, 301, 400, 401, 403, 404, 405, 408, 409, 410, 413, 415, 422, 425, 429, 431, 499, 500, 501, 502, 503, 504, 520, 599)
    private val codes = listOf(null, "session_not_found", "run_not_found", "permission_denied", "not_found", "idempotency_key_conflict", "rate_limit_exceeded", "runtime_draining", "gateway_draining", "storage_unavailable", "run_not_accepting_steer", "steer_not_accepted", "steer_failed", "invalid_steer_input", "session_active_turn", "anything")
    private fun e(status: Int, code: String?, agent: Boolean) = ApiException(Kind.Server, status, code, said = if (agent) "said" else null)
    private fun all(list: Set<Pair<Int, String?>>, any: Set<Int>, f: (ApiException) -> Boolean) {
        for (s in statuses) for (c in codes) { assertEquals("$s $c", s in any || (s to c) in list, f(e(s, c, true))); assertEquals("$s $c, not from the agent", false, f(e(s, c, false))) }
        for (c in listOf(java.net.ConnectException("refused"), java.net.UnknownHostException("x"), java.net.NoRouteToHostException("x"))) assertEquals("$c", true, f(ApiException(Kind.Network, cause = c)))
        for (c in listOf(null, java.net.SocketTimeoutException("x"), java.net.SocketException("reset"), java.io.EOFException(), javax.net.ssl.SSLException("x"))) assertEquals("$c", false, f(ApiException(Kind.Network, cause = c)))
        assertEquals("an answer that can't be read", false, f(ApiException(Kind.Server, said = "Unexpected response")))
        for (own in listOf("stopped_before_send", "address_changed", "key_too_old", "key_unreadable")) { assertEquals(own, true, f(ApiException(Kind.BadRequest, code = own))); assertEquals("$own from outside", false, f(e(500, own, true))) }
    }
    @Test fun run() = all(setOf(404 to null, 404 to "session_not_found", 409 to "permission_denied", 409 to "not_found", 429 to "rate_limit_exceeded", 503 to "runtime_draining", 503 to "gateway_draining"), setOf(400, 401, 403, 413), Refusals::run)
    @Test fun steer() = all(setOf(400 to "invalid_steer_input", 404 to "run_not_found", 409 to "run_not_accepting_steer", 409 to "steer_not_accepted", 409 to "permission_denied", 429 to "rate_limit_exceeded", 503 to "runtime_draining", 503 to "gateway_draining"), setOf(401, 403, 413), Refusals::steer)
    @Test fun prompt() { for (s in statuses) for (c in codes) { assertEquals("$s $c", s == 400 || s == 404 || s == 409, Refusals.promptGone(e(s, c, true))); assertEquals("$s $c", false, Refusals.promptGone(e(s, c, false))) } }
}
