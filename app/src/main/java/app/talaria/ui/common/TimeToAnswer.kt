package app.talaria.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.talaria.api.approvalDeadline
import app.talaria.run.RunUi
import kotlinx.coroutines.delay

private const val MINUTE = 60_000L

/**
 * HOME-5: how long is left to answer what [s] waits for (its card's own prompt and calculation), for a row and the tasks sheet:
 * "4 min left", "under 1 min", "up to 4 min" when the limit is the app's own guess. A question, or no known limit: "waiting 3 min".
 * Also "up to" when the phone saw it late (after a restart, or a lost connection): the limit had started before.
 * [elapsedMs]: the phone's running clock, as the card reads it; [nowMs]: the time of day.
 */
fun timeToAnswer(s: RunUi, estimatedMinutes: Int, elapsedMs: Long, nowMs: Long): String = look(s, estimatedMinutes, elapsedMs, nowMs).first

/** By the time of day it was raised clearly before this phone first saw it. Only ever makes the words less sure: the two clocks can differ. */
private fun seenLate(p: app.talaria.api.Prompt, elapsedMs: Long, nowMs: Long): Boolean =
    p.receivedAtMs > 0 && p.observedElapsedMs?.let { (nowMs - p.receivedAtMs) - (elapsedMs - it) > 5_000 } == true

/** The words, and how long until they can change. */
private fun look(s: RunUi, estimatedMinutes: Int, elapsedMs: Long, nowMs: Long): Pair<String, Long> {
    val p = s.approval ?: s.question ?: return "now" to MINUTE
    p.approvalDeadline(estimatedMinutes)?.let { d ->
        val left = d.atElapsedMs - elapsedMs
        return when {
            left <= 0 -> "may have run out"
            left < MINUTE -> "under 1 min"
            d.estimated || seenLate(p, elapsedMs, nowMs) -> "up to ${(left + MINUTE - 1) / MINUTE} min" // a guess is never made smaller than it is
            else -> "${left / MINUTE} min left"
        } to if (left <= 0) MINUTE else left % MINUTE + 1
    }
    val waited = (nowMs - p.receivedAtMs).coerceAtLeast(0)
    return when {
        p.receivedAtMs <= 0 || waited < MINUTE -> "now"
        waited < 60 * MINUTE -> "waiting ${waited / MINUTE} min"
        else -> "waiting ${waited / (60 * MINUTE)} h"
    } to MINUTE - waited % MINUTE
}

/** [timeToAnswer], looked at again only when the minute changes, and when the app comes back to the screen (a sleeping phone holds the wait). */
@Composable
fun rememberTimeToAnswer(s: RunUi, estimatedMinutes: Int, elapsedMs: () -> Long): String {
    val asked = s.approval ?: s.question
    var said by remember(asked, estimatedMinutes) { mutableStateOf(timeToAnswer(s, estimatedMinutes, elapsedMs(), System.currentTimeMillis())) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(asked, estimatedMinutes, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { val (words, next) = look(s, estimatedMinutes, elapsedMs(), System.currentTimeMillis()); said = words; delay(next) }
        }
    }
    return said
}
