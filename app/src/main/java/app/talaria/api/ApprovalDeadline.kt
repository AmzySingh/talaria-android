package app.talaria.api

const val DEFAULT_APPROVAL_TIMEOUT_MINUTES = 5
val APPROVAL_TIMEOUT_MINUTES = 1..60

/** An upper bound from local receipt. Comparing the phone and agent's wall clocks could expire it early. */
data class ApprovalDeadline(val atElapsedMs: Long, val estimated: Boolean) {
    fun expired(elapsedMs: Long): Boolean = !estimated && elapsedMs >= atElapsedMs
}

fun Prompt.approvalDeadline(estimatedMinutes: Int): ApprovalDeadline? {
    if (kind != Prompt.Kind.Approval || !serverTimed || receivedAtMs <= 0) return null
    val observed = observedElapsedMs?.takeIf { it >= 0 } ?: return null
    val seconds = timeoutS
        ?: estimatedMinutes.takeIf { it in APPROVAL_TIMEOUT_MINUTES }?.let { it * 60.0 }
        ?: return null
    val waitMs = (seconds * 1000).toLong()
    if (waitMs !in 1..(Long.MAX_VALUE - observed)) return null
    return ApprovalDeadline(observed + waitMs, estimated = timeoutS == null)
}
