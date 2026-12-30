package online.hamlog.mobile

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QsoFormRulesTest {
    private fun time(value: String) = LocalTime.parse(value)

    @Test fun movingStartForwardDoesNotCreateDayLongQso() {
        assertEquals(time("14:05"), QsoTimes.endAfterStartChange(time("14:00"), time("14:05"), time("14:00")))
        assertEquals(time("14:05"), QsoTimes.endAfterStartChange(time("14:00"), time("14:05"), time("14:02")))
        assertEquals(time("14:10"), QsoTimes.endAfterStartChange(time("14:00"), time("14:05"), time("14:10")))
    }

    @Test fun keepsContactsCrossingMidnight() {
        val date = LocalDate.of(2026, 12, 30)
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 3), QsoTimes.endDateTime(date, time("23:58"), time("00:03")))
        assertEquals(LocalDateTime.of(2026, 12, 30, 12, 0), QsoTimes.endDateTime(date, time("12:00"), time("12:00")))
    }

    @Test fun detectsFutureTimeWithClockTolerance() {
        val now = LocalDateTime.of(2026, 12, 30, 12, 0)
        assertFalse(QsoTimes.isInFuture(now.plusMinutes(3), now))
        assertTrue(QsoTimes.isInFuture(now.plusHours(1), now))
    }

    @Test fun switchesOnlyStandardReports() {
        assertEquals("599", SignalReports.forMode("CW", "59"))
        assertEquals("59", SignalReports.forMode("SSB", "599"))
        assertEquals("57", SignalReports.forMode("CW", "57"))
        assertEquals("59", SignalReports.forMode("FT8", "59"))
    }

    @Test fun bandAndModeNamesAreNotCallsigns() {
        listOf("20M", "160M", "70CM", "FT8", "FT4", "JT65", "PSK31", "MSK144", "FST4").forEach {
            assertNull(it, HamlogSessionProfile.validCallsign(it))
        }
        listOf("R8CEW", "UA1ABC", "K1ABC/P", "R2026NY", "4X1AB", "G4M", "M0ABC").forEach {
            assertEquals(it, HamlogSessionProfile.validCallsign(it))
        }
    }
}
