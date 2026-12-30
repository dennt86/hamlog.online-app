package online.hamlog.mobile

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualQsoTest {
    private val start = LocalDateTime.of(2026, 11, 22, 20, 15)

    private fun input(
        call: String = "ua1abc",
        mode: String = "FT8",
        frequency: String = "14,074",
        end: LocalDateTime = start.plusMinutes(1),
        comment: String = "Привет"
    ) = ManualQsoInput(call, mode, frequency, "KO85", "59", "59", start, end, "r8cew", "KO85", comment)

    @Test fun buildsAdifWithNormalizedValuesAndUtf8Length() {
        val adif = input().toAgentQso().toAdif()

        assertTrue(adif.contains("<call:6>UA1ABC"))
        assertTrue(adif.contains("<mode:3>FT8"))
        assertTrue(adif.contains("<band:3>20m"))
        assertTrue(adif.contains("<freq:9>14.074000"))
        assertTrue(adif.contains("<station_callsign:5>R8CEW"))
        assertTrue(adif.contains("<comment:12>Привет"))
    }

    @Test fun mapsFt4ToAdifSubmode() {
        val adif = input(mode = "ft4").toAgentQso().toAdif()
        assertTrue(adif.contains("<mode:4>MFSK"))
        assertTrue(adif.contains("<submode:3>FT4"))
    }

    @Test fun rejectsBadCallFrequencyAndReversedTime() {
        assertTrue(runCatching { input(call = "NOT A CALL").toAgentQso() }.isFailure)
        assertTrue(runCatching { input(frequency = "14.074GHz").toAgentQso() }.isFailure)
        assertTrue(runCatching { input(end = start.minusMinutes(1)).toAgentQso() }.isFailure)
    }

    @Test fun acceptsFrequencyWithCommaDecimalSeparator() {
        assertEquals(14_074_000L, input().toAgentQso().frequencyHz)
    }

    @Test fun includesAutomaticallySelectedStationOperatorInAdif() {
        val adif = input().copy(operator = "r8cew").toAgentQso().toAdif()
        assertTrue(adif.contains("<operator:5>R8CEW"))
    }

    @Test fun convertsEnteredLocalTimeToUtc() {
        val previous = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Yekaterinburg"))
        try {
            val adif = input().copy(dateTimeOn = LocalDateTime.of(2026, 11, 22, 2, 15), dateTimeOff = LocalDateTime.of(2026, 11, 22, 2, 16)).toAgentQso().toAdif()
            assertTrue(adif, adif.contains("<qso_date:8>20261121<time_on:6>211500"))
        } finally { java.util.TimeZone.setDefault(previous) }
    }
}
