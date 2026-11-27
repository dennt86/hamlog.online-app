package online.hamlog.mobile

import java.time.LocalDateTime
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

object HamlogSessionProfile {
    const val PREFS = "manual_qso_preferences"
    const val STATION_CALLSIGN = "site_station_callsign"
    const val STATION_CALLSIGNS = "site_station_callsigns"
    const val STATION_OPERATOR = "site_station_operator"
    const val STATION_LOCATOR = "site_station_locator"
    private val CALLSIGN_PATTERN = Regex("(?=.*[A-Z])(?=.*[0-9])[A-Z0-9/]{3,20}")

    fun validCallsign(value: String): String? = value.trim().uppercase(Locale.ROOT)
        .takeIf { CALLSIGN_PATTERN.matches(it) }
}
