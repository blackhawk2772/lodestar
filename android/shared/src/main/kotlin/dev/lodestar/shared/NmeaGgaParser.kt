package dev.lodestar.shared

/**
 * Minimal parser for NMEA 0183 GGA sentences (`$GPGGA`, `$GNGGA`, etc.) used to extract
 * geoid separation and MSL altitude on Android devices without API 34 `AltitudeConverter`.
 */
object NmeaGgaParser {
    private const val MIN_FIELDS = 13
    private const val MIN_GEOID_SEP_METERS = -150.0
    private const val MAX_GEOID_SEP_METERS = 150.0
    private const val MIN_MSL_ALT_METERS = -1_000.0
    private const val MAX_MSL_ALT_METERS = 20_000.0

    fun parseGeoidSeparationMeters(sentence: String): Double? {
        val fields = parseValidGgaFields(sentence) ?: return null
        if (!fields[12].equals("M", ignoreCase = true)) return null
        val value = fields[11].toDoubleOrNull() ?: return null
        if (!value.isFinite() || value !in MIN_GEOID_SEP_METERS..MAX_GEOID_SEP_METERS) return null
        return value
    }

    fun parseMslAltitudeMeters(sentence: String): Double? {
        val fields = parseValidGgaFields(sentence) ?: return null
        if (!fields[10].equals("M", ignoreCase = true)) return null
        val value = fields[9].toDoubleOrNull() ?: return null
        if (!value.isFinite() || value !in MIN_MSL_ALT_METERS..MAX_MSL_ALT_METERS) return null
        return value
    }

    private fun parseValidGgaFields(sentence: String): List<String>? {
        val trimmed = sentence.trim()
        if (!trimmed.startsWith('$')) return null

        val starIndex = trimmed.indexOf('*')
        val body: String
        if (starIndex >= 0) {
            body = trimmed.substring(1, starIndex)
            val checksumHex = trimmed.substring(starIndex + 1)
            if (checksumHex.length < 2) return null
            val expected = checksumHex.substring(0, 2).toIntOrNull(16) ?: return null
            var actual = 0
            for (ch in body) {
                actual = actual xor ch.code
            }
            if (actual != expected) return null
        } else {
            body = trimmed.substring(1)
        }

        val fields = body.split(',')
        if (fields.size < MIN_FIELDS) return null

        val header = fields[0]
        if (header.length < 3 || !header.endsWith("GGA")) return null

        val fixQuality = fields[6].toIntOrNull() ?: return null
        if (fixQuality <= 0) return null

        return fields
    }
}
