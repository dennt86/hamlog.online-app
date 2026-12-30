package online.hamlog.mobile

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

data class ManualQsoInput(
    val call: String,
    val mode: String,
    val frequencyMhz: String,
    val grid: String,
    val rstSent: String,
    val rstRcvd: String,
    val dateTimeOn: LocalDateTime,
    val dateTimeOff: LocalDateTime,
    val myCall: String,
    val myGrid: String,
    val comments: String,
    val operator: String? = null
) {
    fun toAgentQso(): AgentQso {
        val normalizedCall = call.trim().uppercase(Locale.ROOT)
        val normalizedMyCall = myCall.trim().uppercase(Locale.ROOT)
        val normalizedMode = mode.trim().uppercase(Locale.ROOT)
        val normalizedGrid = grid.trim().uppercase(Locale.ROOT)
        val normalizedMyGrid = myGrid.trim().uppercase(Locale.ROOT)
        val mhz = frequencyMhz.trim().replace(',', '.').toDoubleOrNull()
            ?: throw IllegalArgumentException("Укажите частоту в МГц, например 14,074")
        require(normalizedCall.matches(CALLSIGN)) { "Проверьте позывной корреспондента" }
        require(normalizedMyCall.matches(CALLSIGN)) { "Укажите ваш позывной" }
        require(normalizedMode.matches(MODE)) { "Выберите корректный режим" }
        require(mhz in 0.0001..300000.0) { "Частота должна быть указана в МГц" }
        val frequencyHz = (mhz * 1_000_000.0).roundToLong()
        val qso = AgentQso(
            call = normalizedCall,
            grid = normalizedGrid,
            mode = normalizedMode,
            rstSent = rstSent.trim().uppercase(Locale.ROOT),
            rstRcvd = rstRcvd.trim().uppercase(Locale.ROOT),
            off = dateTimeOff.atZone(ZoneId.systemDefault()).toInstant(),
            frequencyHz = frequencyHz,
            power = null,
            comments = comments.trim().take(256).ifBlank { null },
            name = null,
            on = dateTimeOn.atZone(ZoneId.systemDefault()).toInstant(),
            operator = operator?.trim()?.uppercase(Locale.ROOT)?.ifBlank { null },
            myCall = normalizedMyCall,
            myGrid = normalizedMyGrid
        )
        require(normalizedGrid.isEmpty() || normalizedGrid.matches(GRID)) { "Проверьте локатор корреспондента" }
        require(normalizedMyGrid.isEmpty() || normalizedMyGrid.matches(GRID)) { "Проверьте ваш локатор" }
        require(qso.rstSent.matches(REPORT) && qso.rstRcvd.matches(REPORT)) { "Отчёты RST должны содержать 1–8 символов" }
        require(dateTimeOff >= dateTimeOn) { "Время окончания не может быть раньше начала" }
        require(qso.band().isNotEmpty()) { "Для этой частоты не определён любительский диапазон" }
        return qso
    }

    companion object {
        private val CALLSIGN = Regex("(?=.*[A-Z])(?=.*[0-9])[A-Z0-9/]{3,20}")
        private val MODE = Regex("[A-Z0-9_+/-]{1,16}")
        private val GRID = Regex("[A-R]{2}[0-9]{2}(?:[A-X]{2}(?:[0-9]{2}(?:[A-X]{2})?)?)?")
        private val REPORT = Regex("[A-Z0-9+/-]{1,8}")
    }
}

/** Time rules of the manual form, kept free of Android classes so they can be unit tested. */
object QsoTimes {
    /** Moving the start must not leave an earlier end behind: that would log an almost 24-hour QSO. */
    fun endAfterStartChange(oldStart: LocalTime, newStart: LocalTime, end: LocalTime): LocalTime =
        if (end == oldStart || end.isBefore(newStart)) newStart else end

    /** An end earlier than the start means the contact crossed midnight. */
    fun endDateTime(date: LocalDate, start: LocalTime, end: LocalTime): LocalDateTime =
        LocalDateTime.of(if (end.isBefore(start)) date.plusDays(1) else date, end)

    fun isInFuture(value: LocalDateTime, now: LocalDateTime): Boolean = value.isAfter(now.plusMinutes(5))
}

object SignalReports {
    /** Swaps only the untouched standard reports; a report typed by the operator is never changed. */
    fun forMode(mode: String, current: String): String = when {
        current != "59" && current != "599" -> current
        mode in setOf("CW", "RTTY", "PSK31") -> "599"
        mode in setOf("SSB", "USB", "LSB", "FM", "AM") -> "59"
        else -> current
    }
}

object HamlogSessionProfile {
    const val PREFS = "manual_qso_preferences"
    const val STATION_CALLSIGN = "site_station_callsign"
    const val STATION_CALLSIGNS = "site_station_callsigns"
    const val STATION_OPERATOR = "site_station_operator"
    const val STATION_LOCATOR = "site_station_locator"
    private val CALLSIGN_PATTERN = Regex("(?=.*[A-Z])(?=.*[0-9])[A-Z0-9/]{3,20}")

    // Band and mode filters on HAMLOG pages look like callsigns ("20M", "FT8") but never are.
    private val BAND_OR_MODE_PATTERN = Regex(
        "[0-9]+(?:MM|CM|M)|FT[0-9]+|FST4W?|JT[0-9]+[A-Z]?|JS8|Q65[A-E]?|MSK144|FSK441|B?PSK[0-9]+|QPSK[0-9]+|MFSK[0-9]+|OLIVIA[0-9/]*"
    )

    fun validCallsign(value: String): String? = value.trim().uppercase(Locale.ROOT)
        .takeIf { CALLSIGN_PATTERN.matches(it) && !BAND_OR_MODE_PATTERN.matches(it) }
}
