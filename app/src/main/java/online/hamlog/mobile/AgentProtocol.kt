package online.hamlog.mobile

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class AgentQso(
    val call: String, val grid: String, val mode: String, val rstSent: String, val rstRcvd: String,
    val off: Instant, val frequencyHz: Long, val power: String?, val comments: String?, val name: String?,
    val on: Instant, val operator: String?, val myCall: String, val myGrid: String?
) {
    fun band(): String {
        val ranges = listOf(
            "2190m" to (135700L to 137800L), "630m" to (472000L to 479000L), "560m" to (501000L to 504000L),
            "160m" to (1800000L to 2000000L), "80m" to (3500000L to 4000000L), "60m" to (5060000L to 5450000L),
            "40m" to (7000000L to 7300000L), "30m" to (10100000L to 10150000L), "20m" to (14000000L to 14350000L),
            "17m" to (18068000L to 18168000L), "15m" to (21000000L to 21450000L), "12m" to (24890000L to 24990000L),
            "10m" to (28000000L to 29700000L), "8m" to (40000000L to 45000000L), "6m" to (50000000L to 54000000L),
            "5m" to (54000001L to 69900000L), "4m" to (70000000L to 71000000L), "2m" to (144000000L to 148000000L),
            "1.25m" to (222000000L to 225000000L), "70cm" to (420000000L to 450000000L), "33cm" to (902000000L to 928000000L),
            "23cm" to (1240000000L to 1300000000L), "13cm" to (2300000000L to 2450000000L), "9cm" to (3300000000L to 3500000000L),
            "6cm" to (5650000000L to 5925000000L), "3cm" to (10000000000L to 10500000000L),
            "1.25cm" to (24000000000L to 24250000000L), "6mm" to (47000000000L to 47200000000L),
            "4mm" to (75500000000L to 81000000000L), "2.5mm" to (119980000000L to 120020000000L),
            "2mm" to (142000000000L to 149000000000L), "1mm" to (241000000000L to 250000000000L)
        )
        return ranges.firstOrNull { frequencyHz in it.second.first..it.second.second }?.first.orEmpty()
    }

    fun toAdif(): String {
        val program = "HAMLOG Agent Android 1.0"
        val out = StringBuilder("<adif_ver:5>3.1.0<programid:${program.length}>$program<EOH>")
        fun field(name: String, value: String?) {
            if (value.isNullOrEmpty()) return
            // ADIF lengths count UTF-8 bytes, which matters for Cyrillic comments/names.
            out.append('<').append(name).append(':').append(value.toByteArray(Charsets.UTF_8).size).append('>').append(value)
        }
        field("call", call); field("gridsquare", grid)
        val upperMode = mode.uppercase()
        if (upperMode == "FT4" || upperMode == "FST4") { field("mode", "MFSK"); field("submode", upperMode) } else field("mode", upperMode)
        field("rst_sent", rstSent); field("rst_rcvd", rstRcvd)
        // ADIF times are UTC, and the desktop HAMLOG Agent sends UTC as well.
        val utc = ZoneOffset.UTC
        field("qso_date", DateTimeFormatter.ofPattern("yyyyMMdd").withZone(utc).format(on))
        field("time_on", DateTimeFormatter.ofPattern("HHmmss").withZone(utc).format(on))
        field("qso_date_off", DateTimeFormatter.ofPattern("yyyyMMdd").withZone(utc).format(off))
        field("time_off", DateTimeFormatter.ofPattern("HHmmss").withZone(utc).format(off))
        field("band", band()); field("freq", "%.6f".format(java.util.Locale.US, frequencyHz / 1_000_000.0))
        field("station_callsign", myCall); field("my_gridsquare", myGrid); field("tx_pwr", power)
        field("comment", comments); field("name", name); field("operator", operator)
        out.append("<EOR>")
        return out.toString()
    }
}

object WsjtxPacketParser {
    private const val MAGIC = 0xadbccbda.toInt()
    private const val QSO_LOGGED = 5

    fun isHeartbeat(bytes: ByteArray): Boolean = runCatching {
        bytes.size >= 16 && ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).let {
            it.int == MAGIC && it.int in 2..3 && it.int == 0
        }
    }.getOrDefault(false)

    fun parse(bytes: ByteArray): AgentQso? = runCatching {
        require(bytes.size in 16..2048)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require(buffer.int == MAGIC)
        val schema = buffer.int
        require(schema in 2..3)
        require(buffer.int == QSO_LOGGED)
        val reader = QtReader(buffer)
        val isJtdx = reader.string().orEmpty().contains("JTDX", ignoreCase = true)
        val off = reader.dateTime(isJtdx)
        val call = reader.string().orEmpty()
        val grid = reader.string().orEmpty()
        val frequency = buffer.long
        val mode = reader.string().orEmpty()
        val rstSent = reader.string().orEmpty()
        val rstRcvd = reader.string().orEmpty()
        val power = reader.string()
        val comments = reader.string()
        val name = reader.string()
        val on = reader.dateTime(isJtdx)
        val operator = reader.string()
        val myCall = reader.string().orEmpty()
        val myGrid = reader.string()
        reader.string() // SNT, retained by the desktop parser but not sent to ADIF
        reader.string() // RCV
        require(call.matches(CALLSIGN_PATTERN) && myCall.matches(CALLSIGN_PATTERN))
        require(mode.matches(MODE_PATTERN))
        require(frequency in MIN_FREQUENCY_HZ..MAX_FREQUENCY_HZ)
        require(grid.isEmpty() || grid.matches(GRID_PATTERN))
        require(myGrid.isNullOrEmpty() || myGrid.matches(GRID_PATTERN))
        AgentQso(call, grid, mode, rstSent, rstRcvd, off, frequency, power, comments, name, on, operator, myCall, myGrid)
    }.getOrNull()

    private class QtReader(private val buffer: ByteBuffer) {
        fun string(): String? {
            require(buffer.remaining() >= 4)
            val length = buffer.int
            if (length == -1) return null
            require(length in 0..buffer.remaining())
            val value = ByteArray(length); buffer.get(value)
            return String(value, Charsets.UTF_8)
        }

        fun dateTime(isJtdx: Boolean): Instant {
            require(buffer.remaining() >= 13)
            val julianDay = buffer.long
            val millis = buffer.int.toLong()
            val timeSpec = buffer.get().toInt() and 0xff
            require(timeSpec == 0 || timeSpec == 1)
            require(millis in 0 until MILLIS_PER_DAY)
            // LocalTime (0) is local wall time in WSJT-X, but JTDX puts UTC there under the same
            // marker; the desktop agent makes the same exception. UTC (1) is always UTC.
            val zone = if (timeSpec == 0 && !isJtdx) ZoneId.systemDefault() else ZoneOffset.UTC
            return LocalDate.ofEpochDay(julianDay - 2_440_588L).atStartOfDay(zone).toInstant().plusMillis(millis)
        }
    }

    private val CALLSIGN_PATTERN = Regex("(?=.*[A-Z])(?=.*[0-9])[A-Z0-9/]{3,20}", RegexOption.IGNORE_CASE)
    private val MODE_PATTERN = Regex("[A-Z0-9_+/-]{1,16}", RegexOption.IGNORE_CASE)
    private val GRID_PATTERN = Regex("[A-R]{2}[0-9]{2}(?:[A-X]{2}(?:[0-9]{2}(?:[A-X]{2})?)?)?", RegexOption.IGNORE_CASE)
    private const val MIN_FREQUENCY_HZ = 100_000L
    private const val MAX_FREQUENCY_HZ = 300_000_000_000L
    private const val MILLIS_PER_DAY = 86_400_000L
}

/** HAMLOG answered and definitely refused the request, unlike a lost connection with an unknown outcome. */
class HamlogRejectedException(message: String) : IllegalStateException(message)

object HamlogAgentApi {
    private const val ENDPOINT = "https://hamlog.online/api/agent/"

    fun checkKey(apiKey: String): String {
        val response = post(JSONObject().put("KEYSTATUS", JSONObject().put("APIKEY", apiKey)))
        if (response.optString("STATUS") != "OK") throw HamlogRejectedException(response.optString("ERROR", "Ключ HAMLOG отклонён"))
        return HamlogSessionProfile.validCallsign(response.optString("CALLSIGN", ""))
            ?: throw IllegalStateException("HAMLOG вернул некорректный позывной для ключа")
    }

    fun reportAdif(apiKey: String, adif: String) {
        require(adif.isNotBlank() && adif.length <= MAX_ADIF_CHARS)
        val response = post(JSONObject().put("ADIFADD", JSONObject().put("APIKEY", apiKey).put("ADIFDATA", adif)))
        if (response.optString("STATUS") != "OK") throw HamlogRejectedException(response.optString("ERROR", "HAMLOG отклонил QSO"))
    }

    fun logout(apiKey: String) {
        val response = post(JSONObject().put("LOGOUT", JSONObject().put("APIKEY", apiKey)))
        if (response.optString("STATUS") != "OK") throw HamlogRejectedException(response.optString("ERROR", "HAMLOG не завершил сессию"))
    }

    private fun post(payload: JSONObject): JSONObject {
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setRequestProperty("User-Agent", "HAMLOG Agent Android/1.0")
        val requestBody = payload.toString().toByteArray(Charsets.UTF_8)
        connection.setFixedLengthStreamingMode(requestBody.size)
        try {
            connection.outputStream.use { it.write(requestBody) }
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HAMLOG ответил HTTP $code")
            val body = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_RESPONSE_BYTES) throw IllegalStateException("Слишком большой ответ HAMLOG")
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
            return JSONObject(body)
        } finally { connection.disconnect() }
    }

    private const val MAX_RESPONSE_BYTES = 64 * 1024
    private const val MAX_ADIF_CHARS = 16 * 1024
}
