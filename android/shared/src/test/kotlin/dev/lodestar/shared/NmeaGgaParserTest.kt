package dev.lodestar.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NmeaGgaParserTest {
    private fun withChecksum(body: String): String {
        var xor = 0
        for (ch in body) {
            xor = xor xor ch.code
        }
        return "\$$body*${xor.toString(16).uppercase().padStart(2, '0')}"
    }

    @Test
    fun parsesValidGnggaAndGpggaGeoidSeparationAndMslAltitude() {
        // Europe positive geoid separation (+46.9 m)
        val gngga = withChecksum("GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,")
        assertEquals(46.9, NmeaGgaParser.parseGeoidSeparationMeters(gngga))
        assertEquals(545.4, NmeaGgaParser.parseMslAltitudeMeters(gngga))

        // US negative geoid separation (-34.0 m)
        val gpgga = withChecksum("GPGGA,184353.07,3746.494,N,12225.164,W,2,10,0.8,15.2,M,-34.0,M,,")
        assertEquals(-34.0, NmeaGgaParser.parseGeoidSeparationMeters(gpgga))
        assertEquals(15.2, NmeaGgaParser.parseMslAltitudeMeters(gpgga))
    }

    @Test
    fun rejectsBadChecksumNoFixNonGgaMissingAndOutOfRangeValues() {
        // Bad checksum
        val badChecksum = "\$GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*00"
        assertNull(NmeaGgaParser.parseGeoidSeparationMeters(badChecksum))
        assertNull(NmeaGgaParser.parseMslAltitudeMeters(badChecksum))

        // Fix quality 0 (no fix)
        val noFix = withChecksum("GNGGA,123519,4807.038,N,01131.000,E,0,00,99.9,545.4,M,46.9,M,,")
        assertNull(NmeaGgaParser.parseGeoidSeparationMeters(noFix))
        assertNull(NmeaGgaParser.parseMslAltitudeMeters(noFix))

        // Non-GGA sentence
        val rmc = withChecksum("GPRMC,123519,A,4807.038,N,01131.000,E,022.4,084.4,230394,003.1,W")
        assertNull(NmeaGgaParser.parseGeoidSeparationMeters(rmc))
        assertNull(NmeaGgaParser.parseMslAltitudeMeters(rmc))

        // Empty / missing geoid separation field
        val missingGeoid = withChecksum("GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,,M,,")
        assertNull(NmeaGgaParser.parseGeoidSeparationMeters(missingGeoid))
        assertEquals(545.4, NmeaGgaParser.parseMslAltitudeMeters(missingGeoid))

        // Out-of-range geoid separation and altitude
        val outOfRange = withChecksum("GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,25000.0,M,200.0,M,,")
        assertNull(NmeaGgaParser.parseGeoidSeparationMeters(outOfRange))
        assertNull(NmeaGgaParser.parseMslAltitudeMeters(outOfRange))

        // Wrong units
        val badUnits = withChecksum("GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,F,46.9,F,,")
        assertNull(NmeaGgaParser.parseGeoidSeparationMeters(badUnits))
        assertNull(NmeaGgaParser.parseMslAltitudeMeters(badUnits))
    }
}
