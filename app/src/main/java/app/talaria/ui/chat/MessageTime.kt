package app.talaria.ui.chat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** #221: what a message's time is said with: which day it is, where, and 12 or 24 hours as the phone is set. */
internal data class ClockFace(val today: LocalDate, val zone: ZoneId, val hours24: Boolean) {
    companion object {
        /** Tests set the time of day. */
        @Volatile internal var now: () -> Long = System::currentTimeMillis
        fun of(ctx: Context) = ZoneId.systemDefault().let { ClockFace(Instant.ofEpochMilli(now()).atZone(it).toLocalDate(), it, DateFormat.is24HourFormat(ctx)) }
    }
}

/** "14:05"; "22 Dec, 14:05" on another day; with the year if it is another one. No time: null. */
internal fun messageTime(atMs: Long?, face: ClockFace): String? {
    if (atMs == null || atMs <= 0) return null
    val at = Instant.ofEpochMilli(atMs).atZone(face.zone)
    val day = at.toLocalDate()
    fun say(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(at)
    val time = say(if (face.hours24) "HH:mm" else "h:mm a")
    return when {
        day == face.today -> time
        day.year == face.today.year -> say("d MMM") + ", " + time
        else -> say("d MMM yyyy") + ", " + time
    }
}

/** One for a whole chat ([ClockFace] is read once a minute, not by every message). */
internal val LocalClockFace = compositionLocalOf<ClockFace?> { null }

/** Kept right while the chat is open: Android says each minute, and when the clock, its format or the time zone changes. */
@Composable
internal fun rememberClockFace(): ClockFace {
    val ctx = LocalContext.current
    var face by remember { mutableStateOf(ClockFace.of(ctx)) }
    LifecycleStartEffect(ctx) {
        face = ClockFace.of(ctx)
        val says = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { face = ClockFace.of(ctx) } }
        ContextCompat.registerReceiver(ctx, says, IntentFilter(Intent.ACTION_TIME_TICK).apply { addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onStopOrDispose { ctx.unregisterReceiver(says) }
    }
    return face
}

/** #221: "Sent 14:05" or "Received 14:07": small and quiet, read out as it stands. Nothing without a time. */
@Composable
internal fun MessageTime(word: String, atMs: Long?, modifier: Modifier = Modifier) {
    if (atMs == null || atMs <= 0) return
    val time = messageTime(atMs, LocalClockFace.current ?: rememberClockFace()) ?: return
    Text("$word $time", color = T.text3, fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp, modifier = modifier.testTag(if (word == SENT) "sentAt" else "receivedAt"))
}

internal const val SENT = "Sent"
internal const val RECEIVED = "Received"
