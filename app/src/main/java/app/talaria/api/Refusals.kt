package app.talaria.api

import app.talaria.api.ApiException.Kind

/** Which answers prove that a request wasn't carried out (docs/SENDING.md). Everything else may have been. */
object Refusals {
    /** No connection was ever made. */
    fun neverLeft(e: ApiException): Boolean = e.kind == Kind.Network && generateSequence(e as Throwable) { it.cause }.take(8)
        .any { it is java.net.ConnectException || it is java.net.UnknownHostException || it is java.net.NoRouteToHostException }

    /** `POST /v1/runs`. */
    fun run(e: ApiException): Boolean = neverLeft(e) || notPosted(e) || (e.fromAgent && when (e.status) {
        400, 401, 403, 413 -> true
        404 -> e.code == null || e.code == "session_not_found"
        409 -> e.code == "permission_denied" || e.code == "not_found"
        429 -> e.code == "rate_limit_exceeded"
        503 -> e.code == "runtime_draining" || e.code == "gateway_draining"
        else -> false
    })

    /** `POST /v1/runs/{id}/steer`. */
    fun steer(e: ApiException): Boolean = neverLeft(e) || notPosted(e) || (e.fromAgent && when (e.status) {
        400 -> e.code == "invalid_steer_input"
        401, 403, 413 -> true
        404 -> e.code == "run_not_found"
        409 -> e.code == "run_not_accepting_steer" || e.code == "steer_not_accepted" || e.code == "permission_denied"
        429 -> e.code == "rate_limit_exceeded"
        503 -> e.code == "runtime_draining" || e.code == "gateway_draining"
        else -> false
    })

    /** An approval or an answer: Hermes says that this prompt isn't open any more. */
    fun promptGone(e: ApiException): Boolean = e.fromAgent && (e.status == 400 || e.status == 404 || e.status == 409)

    /** Our own refusals, before anything is posted. */
    private fun notPosted(e: ApiException) = e.status == 0 && e.code in listOf("stopped_before_send", "address_changed", "key_too_old", "attachment_gone", ApiException.KEY_UNREADABLE)
}
