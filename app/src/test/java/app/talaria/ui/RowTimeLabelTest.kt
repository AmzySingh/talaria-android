package app.talaria.ui

import app.talaria.ui.list.ChatListModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class RowTimeLabelTest {
    /** A date from an earlier year says which year; this year's don't. */
    @Test fun anOlderDateSaysItsYear() {
        val now = ZonedDateTime.of(2026, 12, 4, 10, 0, 0, 0, ZoneOffset.UTC).toInstant()
        fun at(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 9, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()
        assertFalse(ChatListModel.timeLabel(at(2026, 1, 12), now, ZoneOffset.UTC).contains("2026"))
        assertTrue(ChatListModel.timeLabel(at(2025, 1, 12), now, ZoneOffset.UTC).endsWith("2025"))
        assertTrue(ChatListModel.timeLabel(at(2025, 12, 1), now, ZoneOffset.UTC).endsWith("2025"))
    }
}
