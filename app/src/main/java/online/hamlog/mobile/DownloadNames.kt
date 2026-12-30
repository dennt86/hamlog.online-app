package online.hamlog.mobile

import java.io.ByteArrayOutputStream

/** Picks a safe local filename from a Content-Disposition header (RFC 6266). */
object DownloadNames {
    private val EXTENDED = Regex("""(?:^|;)\s*filename\*\s*=\s*"?([^'";]*)'[^']*'([^;"]+)"?""", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("""(?:^|;)\s*filename\s*=\s*"((?:\\.|[^"\\])*)"""", RegexOption.IGNORE_CASE)
    private val PLAIN = Regex("""(?:^|;)\s*filename\s*=\s*([^;"]+)""", RegexOption.IGNORE_CASE)

    fun choose(contentDisposition: String?, lastPathSegment: String?): String {
        val raw = contentDisposition?.let(::fromHeader) ?: lastPathSegment.orEmpty()
        val cleaned = raw.map { if (it in "/\\:*?\"<>|") '_' else it }.joinToString("")
            .filterNot(Char::isISOControl).trim().trimStart('.')
        // Shorten the name, not the extension: Android picks the opening app by it.
        val extension = cleaned.substringAfterLast('.', "").takeIf { it.length in 1..10 }?.let { ".$it" }.orEmpty()
        return (cleaned.removeSuffix(extension).take(120 - extension.length) + extension).ifBlank { "hamlog-download" }
    }

    private fun fromHeader(header: String): String? {
        EXTENDED.find(header)?.let { match ->
            decode(match.groupValues[2].trim(), match.groupValues[1])?.takeIf(String::isNotBlank)?.let { return it }
        }
        QUOTED.find(header)?.groupValues?.get(1)?.replace(Regex("""\\(.)"""), "$1")?.takeIf(String::isNotBlank)?.let { return it }
        return PLAIN.find(header)?.groupValues?.get(1)?.trim()?.trim('\'')?.takeIf(String::isNotBlank)
    }

    private fun decode(value: String, charset: String): String? = runCatching {
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            if (value[index] == '%') {
                bytes.write(value.substring(index + 1, index + 3).toInt(16))
                index += 3
            } else {
                bytes.write(value[index].toString().toByteArray(Charsets.UTF_8))
                index++
            }
        }
        String(bytes.toByteArray(), charset(charset.trim().ifEmpty { "UTF-8" }))
    }.getOrNull()
}
