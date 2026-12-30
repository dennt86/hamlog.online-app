package online.hamlog.mobile

import android.content.Context
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.roundToLong

/** Reader for the command and numeric-value subset used by OmniRig rig INI files. */
internal class OmniRigProfile private constructor(
    val fileName: String,
    private val sections: Map<String, Map<String, String>>
) {
    private data class StatusValue(
        val section: String,
        val offset: Int,
        val length: Int,
        val format: String,
        val multiply: Double,
        val add: Double
    )

    val displayName: String get() = fileName.removeSuffix(".ini")
    val frequencySetter: RigCommand?
        get() = commandForParameter(listOf("pmFreqA", "pmFreq"), 0.0)
    private val frequencyStatus: StatusValue?
        get() = sections.entries.asSequence()
            .filter { it.key.startsWith("STATUS", ignoreCase = true) }
            .sortedBy { it.key.removePrefix("STATUS").toIntOrNull() ?: Int.MAX_VALUE }
            .mapNotNull { (section, values) ->
                values.entries.firstNotNullOfOrNull { (key, value) ->
                    if (!key.matches(Regex("VALUE\\d+", RegexOption.IGNORE_CASE))) return@firstNotNullOfOrNull null
                    val fields = value.split('|')
                    if (fields.size < 6 || fields.last().trim().uppercase(Locale.US) !in setOf("PMFREQ", "PMFREQA", "PMFREQB")) return@firstNotNullOfOrNull null
                    StatusValue(section, fields[0].toIntOrNull() ?: return@firstNotNullOfOrNull null,
                        fields[1].toIntOrNull() ?: return@firstNotNullOfOrNull null,
                        fields[2].trim(), fields[3].trim().toDoubleOrNull() ?: return@firstNotNullOfOrNull null,
                        fields[4].trim().toDoubleOrNull() ?: return@firstNotNullOfOrNull null)
                }
            }.firstOrNull()

    val isFrequencyCapable: Boolean get() = frequencySetter != null && frequencyStatus != null
    val hasModeCommands: Boolean get() = listOf("pmSSB_U", "pmSSB_L", "pmCW_U", "pmCW_L", "pmDIG_U", "pmDIG_L", "pmAM", "pmFM")
        .any { key -> sections.entries.any { it.key.equals(key, true) && it.value.containsKey("COMMAND") } }
    val hasCatPtt: Boolean get() = pttCommand(true) != null && pttCommand(false) != null

    fun initialize(): List<RigCommand> = sections.entries.asSequence()
        .filter { it.key.startsWith("INIT", ignoreCase = true) }
        .sortedBy { it.key.removePrefix("INIT").toIntOrNull() ?: 0 }
        .mapNotNull { (_, section) -> section["COMMAND"]?.let { RigCommand(parseCommand(it), replyLength(section), section["REPLYEND"]) } }
        .toList()

    fun frequencyQuery(): RigCommand {
        val status = frequencyStatus ?: throw IOException("У профиля $displayName нет команды чтения частоты")
        val section = sections[status.section.uppercase(Locale.US)] ?: throw IOException("Повреждён раздел ${status.section}")
        val raw = section["COMMAND"] ?: throw IOException("В ${status.section} отсутствует CAT-команда")
        val command = parseCommand(raw)
        val configuredLength = replyLength(section)
        // Icom status definitions frequently count the query frame and its data reply together.
        return RigCommand(command, configuredLength, section["REPLYEND"], section["VALIDATE"])
    }

    fun decodeFrequency(reply: ByteArray): Long {
        val status = frequencyStatus ?: throw IOException("В профиле нет описания частоты")
        val value = decodeNumeric(reply, status.offset, status.length, status.format)
        val hz = (value * status.multiply + status.add).roundToLong()
        if (hz !in MIN_HZ..MAX_HZ) throw IOException("Профиль вернул недопустимую частоту: $hz Гц")
        return hz
    }

    fun setFrequency(hz: Long): RigCommand {
        val section = sections.entries.firstOrNull { it.key.equals("pmFreqA", true) && it.value.containsKey("COMMAND") }
            ?: sections.entries.firstOrNull { it.key.equals("pmFreq", true) && it.value.containsKey("COMMAND") }
            ?: throw IOException("У профиля $displayName нет команды установки частоты")
        return commandForSection(section.value, hz.toDouble())
            ?: throw IOException("В профиле $displayName некорректно описана установка частоты")
    }

    fun setMode(mode: String): RigCommand {
        val keys = when (mode.uppercase(Locale.US)) {
            "USB" -> listOf("pmSSB_U")
            "LSB" -> listOf("pmSSB_L")
            "CW", "CW-R" -> listOf("pmCW_U", "pmCW_L")
            "DATA", "RTTY" -> listOf("pmDIG_U", "pmDIG_L")
            "AM" -> listOf("pmAM")
            "FM" -> listOf("pmFM")
            else -> emptyList()
        }
        val entry = keys.firstNotNullOfOrNull { key -> sections.entries.firstOrNull { it.key.equals(key, true) && it.value.containsKey("COMMAND") } }
            ?: throw IOException("CAT-профиль $displayName не задаёт режим $mode")
        return commandForSection(entry.value, null) ?: throw IOException("В профиле $displayName некорректная команда режима")
    }

    fun modeQuery(): RigCommand? {
        val section = sections.entries.asSequence().filter { it.key.startsWith("STATUS", true) }.sortedBy { it.key.removePrefix("STATUS").toIntOrNull() ?: Int.MAX_VALUE }
            .firstOrNull { (_, values) -> values.any { (k, v) -> k.matches(Regex("FLAG\\d+", RegexOption.IGNORE_CASE)) && isModeParameter(v.substringAfterLast('|', v).trim()) } }
            ?: return null
        val raw = section.value["COMMAND"] ?: return null
        val command = parseCommand(raw)
        val configuredLength = replyLength(section.value)
        return RigCommand(command, configuredLength, section.value["REPLYEND"], section.value["VALIDATE"])
    }

    fun decodeMode(reply: ByteArray): String? {
        val section = sections.entries.asSequence().filter { it.key.startsWith("STATUS", true) }.sortedBy { it.key.removePrefix("STATUS").toIntOrNull() ?: Int.MAX_VALUE }
            .firstOrNull { (_, values) -> values.any { (k, v) -> k.matches(Regex("FLAG\\d+", RegexOption.IGNORE_CASE)) && isModeParameter(v.substringAfterLast('|', v).trim()) } }
            ?: return null
        val flags = section.value.entries.filter { it.key.matches(Regex("FLAG\\d+", RegexOption.IGNORE_CASE)) }
        for ((_, raw) in flags) {
            val parameter = raw.substringAfterLast('|').trim().uppercase(Locale.US)
            if (matchesFlag(reply, raw) && isModeParameter(parameter)) return when (parameter) {
                "PMSSB_U" -> "USB"; "PMSSB_L" -> "LSB"; "PMCW_U", "PMCW_L" -> "CW"
                "PMDIG_U", "PMDIG_L" -> "DATA"; "PMAM" -> "AM"; "PMFM" -> "FM"
                else -> null
            }
        }
        return null
    }

    fun pttCommand(transmit: Boolean): RigCommand? {
        val key = if (transmit) "pmTx" else "pmRx"
        val section = sections.entries.firstOrNull { it.key.equals(key, true) }?.value ?: return null
        return commandForSection(section, null)
    }

    private fun commandForParameter(names: List<String>, numeric: Double): RigCommand? {
        val section = names.firstNotNullOfOrNull { name -> sections.entries.firstOrNull { it.key.equals(name, true) && it.value.containsKey("COMMAND") } }?.value ?: return null
        return commandForSection(section, numeric)
    }

    private fun commandForSection(section: Map<String, String>, numeric: Double?): RigCommand? {
        val raw = section["COMMAND"] ?: return null
        val bytes = parseCommand(raw)
        val value = section.entries.firstOrNull { it.key.equals("VALUE", true) }?.value
        if (numeric != null && value != null) {
            val fields = value.split('|')
            if (fields.size < 5) throw IOException("Неверный Value в CAT-профиле")
            val offset = fields[0].toIntOrNull() ?: throw IOException("Неверная позиция Value")
            val length = fields[1].toIntOrNull() ?: throw IOException("Неверная длина Value")
            val format = fields[2].trim()
            val multiplier = fields[3].trim().toDoubleOrNull() ?: throw IOException("Неверный коэффициент CAT-профиля")
            val add = fields[4].trim().toDoubleOrNull() ?: throw IOException("Неверное смещение CAT-профиля")
            val encoded = encodeNumeric((numeric * multiplier + add).roundToLong(), length, format)
            if (offset < 0 || offset + length > bytes.size) throw IOException("Числовое поле Value выходит за границы CAT-команды")
            encoded.copyInto(bytes, offset)
        }
        return RigCommand(bytes, replyLength(section), section["REPLYEND"], section["VALIDATE"])
    }

    private fun matchesFlag(reply: ByteArray, raw: String): Boolean {
        val parameter = raw.substringAfterLast('|', "").trim()
        val bitsAndMask = raw.removeSuffix("|$parameter")
        val bar = bitsAndMask.indexOf('|')
        if (bar < 0) return matchPattern(reply, bitsAndMask)
        val mask = parsePattern(bitsAndMask.substring(0, bar)) ?: return false
        val bits = parsePattern(bitsAndMask.substring(bar + 1)) ?: return false
        if (mask.size != bits.size || reply.size < bits.size) return false
        return bits.indices.all { (reply[it].toInt() and mask[it].toInt()) == (bits[it].toInt() and mask[it].toInt()) }
    }

    private fun matchPattern(reply: ByteArray, pattern: String): Boolean {
        val expected = parsePattern(pattern) ?: return false
        if (reply.size < expected.size) return false
        return expected.indices.all { (expected[it].toInt() and 0xFF) == 0 || expected[it] == reply[it] }
    }

    private fun replyLength(section: Map<String, String>): Int = section.entries.firstOrNull { it.key.equals("REPLYLENGTH", true) }
        ?.value?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    companion object {
        private const val MIN_HZ = 1L
        private const val MAX_HZ = 100_000_000_000L

        fun parse(fileName: String, source: String): OmniRigProfile {
            val sections = linkedMapOf<String, MutableMap<String, String>>()
            var current: MutableMap<String, String>? = null
            source.lineSequence().forEach { original ->
                val line = original.trim()
                if (line.isEmpty() || line.startsWith(';') || line.startsWith('#')) return@forEach
                if (line.startsWith('[') && line.endsWith(']')) {
                    current = linkedMapOf<String, String>().also { sections[line.substring(1, line.length - 1).uppercase(Locale.US)] = it }
                    return@forEach
                }
                val separator = line.indexOf('=')
                if (separator <= 0 || current == null) return@forEach
                val key = line.substring(0, separator).trim().uppercase(Locale.US)
                var value = line.substring(separator + 1).trim()
                // Semicolons inside bracketed text commands are data; spaced semicolons start comments.
                val comment = Regex("\\s+;").find(value)?.range?.first
                if (comment != null) value = value.substring(0, comment).trimEnd()
                current!![key] = value
            }
            return OmniRigProfile(fileName, sections)
        }

        fun parseCommand(raw: String): ByteArray {
            val value = raw.trim()
            if (value.startsWith('(') && value.endsWith(')')) return value.substring(1, value.length - 1).toByteArray(Charsets.US_ASCII)
            val hex = value.replace(".", "").replace(" ", "")
            if (hex.isEmpty() || hex.length % 2 != 0 || !hex.matches(Regex("[0-9A-Fa-f]+"))) throw IOException("Неподдерживаемая CAT-команда в INI-профиле")
            return ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }

        fun parsePattern(raw: String): ByteArray? {
            val value = raw.trim()
            if (value.startsWith('(') && value.endsWith(')')) return value.substring(1, value.length - 1).toByteArray(Charsets.US_ASCII)
            val hex = value.replace(".", "").replace(" ", "")
            if (hex.isEmpty() || hex.length % 2 != 0 || !hex.matches(Regex("[0-9A-Fa-f]+"))) return null
            return ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }

        private fun decodeNumeric(data: ByteArray, offset: Int, length: Int, format: String): Double {
            if (offset < 0 || length <= 0 || offset + length > data.size) throw IOException("Ответ радио короче, чем требует CAT-профиль")
            val bytes = data.copyOfRange(offset, offset + length)
            val value = when (format.lowercase(Locale.US)) {
                "vftext" -> bytes.toString(Charsets.US_ASCII).trim().toDoubleOrNull() ?: throw IOException("В ответе CAT нет числового значения")
                "vfbinl" -> unsignedInteger(bytes.reversedArray()).toDouble()
                "vfbinb" -> unsignedInteger(bytes).toDouble()
                "vfbcdlu", "vfbcdls" -> bcd(bytes.reversedArray(), format.endsWith("S", true), mostSignificantFirst = false)
                "vfbcdbu", "vfbcdbs" -> bcd(bytes, format.endsWith("S", true), mostSignificantFirst = true)
                "vfyaesu" -> yaesuValue(bytes)
                else -> throw IOException("Формат чисел $format пока не поддержан")
            }
            return value
        }

        private fun encodeNumeric(value: Long, length: Int, format: String): ByteArray {
            if (length <= 0 || length > 16) throw IOException("Недопустимая длина поля CAT-профиля")
            return when (format.lowercase(Locale.US)) {
                "vftext" -> {
                    val text = value.toString()
                    if (text.length > length) throw IOException("Частота не помещается в поле CAT-команды")
                    text.padStart(length, '0').toByteArray(Charsets.US_ASCII)
                }
                "vfbinl" -> integerBytes(value, length, littleEndian = true)
                "vfbinb" -> integerBytes(value, length, littleEndian = false)
                "vfbcdlu", "vfbcdls" -> bcdBytes(value, length, littleEndian = true, signed = format.endsWith("S", true))
                "vfbcdbu", "vfbcdbs" -> bcdBytes(value, length, littleEndian = false, signed = format.endsWith("S", true))
                "vfyaesu" -> yaesuBytes(value, length)
                else -> throw IOException("Формат чисел $format пока не поддержан")
            }
        }

        private fun unsignedInteger(bytes: ByteArray): Long {
            var result = 0L
            bytes.forEach { byte ->
                if (result > (Long.MAX_VALUE ushr 8)) throw IOException("Число CAT слишком велико")
                result = (result shl 8) or (byte.toLong() and 0xFF)
            }
            return result
        }

        private fun bcd(bytes: ByteArray, signed: Boolean, mostSignificantFirst: Boolean): Double {
            val digits = StringBuilder()
            val signIndex = if (mostSignificantFirst) 0 else bytes.lastIndex
            val negative = signed && (bytes.getOrNull(signIndex)?.toInt()?.and(0xFF) == 0xFF)
            bytes.forEachIndexed { index, byte ->
                if (signed && index == signIndex) return@forEachIndexed
                val value = byte.toInt() and 0xFF
                val hi = (value ushr 4) and 0xF
                val lo = value and 0xF
                if (hi > 9 || lo > 9) throw IOException("Неверная BCD-цифра в CAT-ответе")
                digits.append(hi).append(lo)
            }
            val number = digits.toString().toDoubleOrNull() ?: 0.0
            return if (negative) -number else number
        }

        private fun integerBytes(value: Long, length: Int, littleEndian: Boolean): ByteArray {
            var remaining = value
            val result = ByteArray(length) { index ->
                val byte = (remaining and 0xFF).toByte(); remaining = remaining ushr 8
                if (littleEndian) byte else 0
            }
            if (!littleEndian) {
                remaining = value
                for (i in result.indices.reversed()) { result[i] = (remaining and 0xFF).toByte(); remaining = remaining ushr 8 }
            }
            if (remaining != 0L) throw IOException("Значение не помещается в двоичное поле CAT")
            return result
        }

        private fun bcdBytes(value: Long, length: Int, littleEndian: Boolean, signed: Boolean): ByteArray {
            if (value < 0 && !signed) throw IOException("Отрицательное значение не поддерживается этим CAT-профилем")
            val text = kotlin.math.abs(value).toString().padStart(length * 2, '0')
            if (text.length > length * 2) throw IOException("Частота не помещается в BCD-поле CAT")
            val result = ByteArray(length)
            for (i in 0 until length) {
                val position = if (littleEndian) text.length - (i + 1) * 2 else i * 2
                result[i] = ((text[position].digitToInt() shl 4) or text[position + 1].digitToInt()).toByte()
            }
            if (signed) result[if (littleEndian) length - 1 else 0] = if (value < 0) 0xFF.toByte() else 0x00
            return result
        }

        private fun yaesuValue(bytes: ByteArray): Double {
            if (bytes.isEmpty()) return 0.0
            val raw = unsignedInteger(bytes)
            return if ((bytes.first().toInt() and 0x80) != 0) -(raw and Long.MAX_VALUE).toDouble() else raw.toDouble()
        }

        private fun yaesuBytes(value: Long, length: Int): ByteArray {
            val bytes = integerBytes(kotlin.math.abs(value), length, littleEndian = false)
            if (value < 0) bytes[0] = (bytes[0].toInt() or 0x80).toByte()
            return bytes
        }

        private fun isModeParameter(value: String): Boolean = value.uppercase(Locale.US) in setOf("PMSSB_U", "PMSSB_L", "PMCW_U", "PMCW_L", "PMDIG_U", "PMDIG_L", "PMAM", "PMFM")
    }
}

internal data class RigCommand(
    val bytes: ByteArray,
    val replyLength: Int = 0,
    val replyEnd: String? = null,
    val validate: String? = null
)

internal object OmniRigProfiles {
    private const val ARCHIVE = "omnirig/RigIni.zip"
    private val cache = mutableMapOf<String, OmniRigProfile>()

    @Synchronized fun list(context: Context): List<OmniRigProfile> {
        if (cache.isEmpty()) {
            ZipInputStream(context.assets.open(ARCHIVE)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".ini", true)) {
                        val source = zip.readBytes().toString(Charsets.ISO_8859_1)
                        val profile = OmniRigProfile.parse(entry.name.substringAfterLast('/'), source)
                        if (runCatching { profile.isFrequencyCapable }.getOrDefault(false)) cache[profile.fileName] = profile
                    }
                    zip.closeEntry()
                }
            }
        }
        return cache.values.sortedBy { it.displayName.lowercase(Locale.US) }
    }

    @Synchronized fun get(context: Context, fileName: String): OmniRigProfile? = list(context).firstOrNull { it.fileName == fileName }
}
