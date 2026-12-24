package app.talaria.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalDeadlineTest {
    private val approval = Prompt(Prompt.Kind.Approval, "a1", 1, receivedAtMs = 100_000,
        serverTimed = true, observedElapsedMs = 100_000)

    @Test fun onlyAnAgentDeadlineExpiresAnApproval() {
        val exact = approval.copy(timeoutS = 120.0).approvalDeadline(5)!!
        val estimate = approval.approvalDeadline(5)!!

        assertEquals(ApprovalDeadline(220_000, estimated = false), exact)
        assertFalse(exact.expired(219_999))
        assertTrue(exact.expired(220_000))
        assertEquals(ApprovalDeadline(400_000, estimated = true), estimate)
        assertFalse(estimate.expired(400_001))
        assertEquals(ApprovalDeadline(160_000, estimated = true), approval.approvalDeadline(1))
    }

    @Test fun anUnknownStartOrInvalidTimeoutHasNoCountdown() {
        assertNull(approval.copy(serverTimed = false, timeoutS = 120.0).approvalDeadline(5))
        assertNull(approval.copy(observedElapsedMs = null).approvalDeadline(5))
        assertNull(approval.copy(receivedAtMs = 0).approvalDeadline(5))
        assertNull(approval.copy(kind = Prompt.Kind.Clarify).approvalDeadline(5))
        assertNull(approval.approvalDeadline(0))
        for (timeout in listOf(0.0, -5.0, Double.NaN, Double.POSITIVE_INFINITY, Double.MAX_VALUE)) {
            assertNull(approval.copy(timeoutS = timeout).approvalDeadline(5))
        }
    }

    @Test fun theAgentsWallClockCannotShortenTheLocalWait() {
        val early = approval.copy(receivedAtMs = 100, timeoutS = 60.0).approvalDeadline(5)
        val late = approval.copy(receivedAtMs = 900_000, timeoutS = 60.0).approvalDeadline(5)
        assertEquals(ApprovalDeadline(160_000, estimated = false), early)
        assertEquals(early, late)
    }
}
