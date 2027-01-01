import Toybox.Lang;
import Toybox.Math;

module LodestarCore {
    const EARTH_RADIUS_M = 6371000.0d;
    const GPS_COURSE_SPEED_THRESHOLD_MPS = 1.39d; // ~5 km/h
    const STALE_THRESHOLD_SECONDS = 60;
    const ACTIVE_POLL_INTERVAL_MS = 12000;
    const BACKGROUND_POLL_INTERVAL_MS = 45000;
    const MIN_DISPLACEMENT_METERS = 3.0d;
    const HEARTBEAT_MS = 30000;
    const QUALITY_NOT_AVAILABLE = 0;
    const QUALITY_LAST_KNOWN = 1;
    const QUALITY_POOR = 2;
    const QUALITY_USABLE = 3;
    const QUALITY_GOOD = 4;
    const GOOD_QUALITY_RETENTION_MS = 20000;
    const MAX_PLAUSIBLE_SPEED_MPS = 45.0d;
    const MIN_TELEPORT_DISTANCE_M = 30.0d;
    const MAX_CONSECUTIVE_TELEPORT_REJECTIONS = 3;
    const CROCKFORD_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    class PositionSample {
        var lat as Double;
        var lng as Double;
        var timestampMs as Number;

        function initialize(latDeg as Double, lngDeg as Double, timeMs as Number) {
            lat = latDeg;
            lng = lngDeg;
            timestampMs = timeMs;
        }
    }

    class TargetView {
        var targetId as String;
        var displayName as String;
        var distanceMeters as Double?;
        var relativeBearingDeg as Double?;
        var elevationDeltaMeters as Double?;
        var isStale as Boolean;
        var stalenessLabel as String?;

        function initialize(
            id as String,
            name as String,
            distM as Double?,
            relBearing as Double?,
            elevDelta as Double?,
            stale as Boolean,
            staleText as String?
        ) {
            targetId = id;
            displayName = name;
            distanceMeters = distM;
            relativeBearingDeg = relBearing;
            elevationDeltaMeters = elevDelta;
            isStale = stale;
            stalenessLabel = staleText;
        }
    }

    function normalizeDegrees360(deg as Double) as Double {
        var mod = deg;
        while (mod < 0.0d) {
            mod += 360.0d;
        }
        while (mod >= 360.0d) {
            mod -= 360.0d;
        }
        return mod;
    }

    function isWhitespace(ch as Char) as Boolean {
        return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r';
    }

    function normalizeDisplayName(raw as String?) as String? {
        if (raw == null) {
            return null;
        }
        var chars = raw.toCharArray();
        var start = 0;
        var end = chars.size() - 1;
        while (start <= end && isWhitespace(chars[start])) {
            start++;
        }
        while (end >= start && isWhitespace(chars[end])) {
            end--;
        }
        if (start > end) {
            return null;
        }
        var trimmed = raw.substring(start, end + 1);
        var len = trimmed.length();
        if (len == 0 || len > 32) {
            return null;
        }
        return trimmed;
    }

    function normalizeJoinCode(raw as String?) as String? {
        if (raw == null) {
            return null;
        }
        var upper = raw.toUpper();
        var chars = upper.toCharArray();
        var out = "";
        for (var i = 0; i < chars.size(); i++) {
            var ch = chars[i];
            if (ch == '-' || isWhitespace(ch)) {
                continue;
            }
            if (ch == 'I' || ch == 'L') {
                ch = '1';
            } else if (ch == 'O') {
                ch = '0';
            }
            var s = ch.toString();
            if (CROCKFORD_ALPHABET.find(s) == null) {
                return null;
            }
            out += s;
        }
        return out.length() == 6 ? out : null;
    }

    function formatJoinCode(raw as String?) as String {
        var clean = normalizeJoinCode(raw);
        if (clean == null) {
            return "";
        }
        return clean.substring(0, 3) + "-" + clean.substring(3, 6);
    }

    function pad2(val as Number) as String {
        return val < 10 ? "0" + val.toString() : val.toString();
    }

    function pad4(val as Number) as String {
        if (val < 10) { return "000" + val.toString(); }
        if (val < 100) { return "00" + val.toString(); }
        if (val < 1000) { return "0" + val.toString(); }
        return val.toString();
    }

    function formatIso8601Utc(
        year as Number,
        month as Number,
        day as Number,
        hour as Number,
        minute as Number,
        second as Number
    ) as String {
        return pad4(year) + "-" + pad2(month) + "-" + pad2(day) + "T" +
            pad2(hour) + ":" + pad2(minute) + ":" + pad2(second) + "Z";
    }

    function parseDigits(iso as String, start as Number, count as Number) as Number? {
        if (iso.length() < start + count) {
            return null;
        }
        var sub = iso.substring(start, start + count);
        var chars = sub.toCharArray();
        var acc = 0;
        for (var i = 0; i < chars.size(); i++) {
            var c = chars[i];
            if (c < '0' || c > '9') {
                return null;
            }
            acc = acc * 10 + (c.toNumber() - '0'.toNumber());
        }
        return acc;
    }

    /**
     * Parses ISO-8601 UTC timestamp ("YYYY-MM-DDTHH:MM:SSZ" with optional fractional seconds)
     * into Unix epoch seconds using Howard Hinnant's civil-to-days formula.
     */
    function parseIso8601UtcEpochSeconds(iso as String?) as Number? {
        if (iso == null || iso.length() < 20) {
            return null;
        }
        var chars = iso.toCharArray();
        if (chars[4] != '-' || chars[7] != '-' || (chars[10] != 'T' && chars[10] != ' ') ||
            chars[13] != ':' || chars[16] != ':') {
            return null;
        }
        var lastChar = chars[chars.size() - 1];
        if (lastChar != 'Z' && lastChar != 'z') {
            return null;
        }
        if (chars.size() > 20) {
            if (chars[19] != '.') {
                return null;
            }
            for (var f = 20; f < chars.size() - 1; f++) {
                if (chars[f] < '0' || chars[f] > '9') {
                    return null;
                }
            }
        }
        var year = parseDigits(iso, 0, 4);
        var month = parseDigits(iso, 5, 2);
        var day = parseDigits(iso, 8, 2);
        var hour = parseDigits(iso, 11, 2);
        var minute = parseDigits(iso, 14, 2);
        var second = parseDigits(iso, 17, 2);
        if (year == null || month == null || day == null || hour == null || minute == null || second == null) {
            return null;
        }
        if (month < 1 || month > 12 || day < 1 || day > 31 || hour > 23 || minute > 59 || second > 59) {
            return null;
        }
        var y = month <= 2 ? year - 1 : year;
        var m = month > 2 ? month - 3 : month + 9;
        var era = y >= 0 ? y / 400 : (y - 399) / 400;
        var yoe = y - era * 400;
        var doy = (153 * m + 2) / 5 + day - 1;
        var doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        var days = era * 146097 + doe - 719468;
        return days * 86400 + hour * 3600 + minute * 60 + second;
    }

    function bearingDegrees(lat1Deg as Double, lng1Deg as Double, lat2Deg as Double, lng2Deg as Double) as Double {
        if (lat1Deg == lat2Deg && lng1Deg == lng2Deg) {
            return 0.0d;
        }
        var lat1 = Math.toRadians(lat1Deg).toDouble();
        var lat2 = Math.toRadians(lat2Deg).toDouble();
        var dLng = Math.toRadians(lng2Deg - lng1Deg).toDouble();
        var y = Math.sin(dLng).toDouble() * Math.cos(lat2).toDouble();
        var x = Math.cos(lat1).toDouble() * Math.sin(lat2).toDouble() -
            Math.sin(lat1).toDouble() * Math.cos(lat2).toDouble() * Math.cos(dLng).toDouble();
        return normalizeDegrees360(Math.toDegrees(Math.atan2(y, x)).toDouble());
    }

    function distanceMeters(lat1Deg as Double, lng1Deg as Double, lat2Deg as Double, lng2Deg as Double) as Double {
        var lat1 = Math.toRadians(lat1Deg).toDouble();
        var lat2 = Math.toRadians(lat2Deg).toDouble();
        var dLat = Math.toRadians(lat2Deg - lat1Deg).toDouble();
        var dLng = Math.toRadians(lng2Deg - lng1Deg).toDouble();
        var sLat = Math.sin(dLat / 2.0d).toDouble();
        var sLng = Math.sin(dLng / 2.0d).toDouble();
        var a = sLat * sLat + Math.cos(lat1).toDouble() * Math.cos(lat2).toDouble() * sLng * sLng;
        if (a < 0.0d) { a = 0.0d; }
        if (a > 1.0d) { a = 1.0d; }
        var c = 2.0d * Math.atan2(Math.sqrt(a).toDouble(), Math.sqrt(1.0d - a).toDouble()).toDouble();
        return EARTH_RADIUS_M * c;
    }

    function relativeBearingDegrees(targetBearingDeg as Double, deviceHeadingDeg as Double) as Double {
        var delta = normalizeDegrees360(targetBearingDeg - deviceHeadingDeg);
        if (delta > 180.0d) {
            delta -= 360.0d;
        }
        return delta;
    }

    function selectHybridHeadingDeg(magHeadingDeg as Double, gpsCourseDeg as Double?, speedMps as Double) as Double {
        if (gpsCourseDeg != null && speedMps >= GPS_COURSE_SPEED_THRESHOLD_MPS) {
            return normalizeDegrees360(gpsCourseDeg);
        }
        return normalizeDegrees360(magHeadingDeg);
    }

    function roundHalfAwayFromZero(val as Double) as Number {
        return val >= 0.0d ? (val + 0.5d).toNumber() : (val - 0.5d).toNumber();
    }

    function shouldAcceptQuality(quality as Number?, nowMs as Number, lastGoodQualityMs as Number?) as Boolean {
        if (quality == null || quality < QUALITY_POOR) {
            return false;
        }
        if (quality >= QUALITY_USABLE) {
            return true;
        }
        if (lastGoodQualityMs != null && (nowMs - lastGoodQualityMs) <= GOOD_QUALITY_RETENTION_MS) {
            return false;
        }
        return true;
    }

    function isTeleportOutlier(
        prevLat as Double,
        prevLng as Double,
        prevMs as Number,
        newLat as Double,
        newLng as Double,
        newMs as Number
    ) as Boolean {
        var dtMs = newMs - prevMs;
        if (dtMs < 0) {
            return true;
        }
        var jumpM = distanceMeters(prevLat, prevLng, newLat, newLng);
        if (dtMs == 0) {
            return jumpM >= MIN_TELEPORT_DISTANCE_M;
        }
        var dtSec = dtMs.toDouble() / 1000.0d;
        return jumpM >= MIN_TELEPORT_DISTANCE_M && (jumpM / dtSec) > MAX_PLAUSIBLE_SPEED_MPS;
    }

    function formatDistance(meters as Double) as String {
        if (meters < 0.0d) { meters = 0.0d; }
        if (meters < 10.0d) {
            return "Nearby";
        }
        if (meters < 100.0d) {
            var rounded5 = roundHalfAwayFromZero(meters / 5.0d) * 5;
            return rounded5.toString() + " m";
        }
        if (meters < 1000.0d) {
            var rounded10 = roundHalfAwayFromZero(meters / 10.0d) * 10;
            if (rounded10 >= 1000) {
                return "1.0 km";
            }
            return rounded10.toString() + " m";
        }
        var kmTenths = roundHalfAwayFromZero(meters / 100.0d);
        var whole = kmTenths / 10;
        var frac = kmTenths % 10;
        return whole.toString() + "." + frac.toString() + " km";
    }

    function formatElevationDelta(deltaMeters as Double) as String {
        var rounded = roundHalfAwayFromZero(deltaMeters);
        if (rounded > 0) {
            return "+" + rounded.toString() + " m";
        }
        return rounded.toString() + " m";
    }

    function isStale(ageSeconds as Number) as Boolean {
        return ageSeconds >= STALE_THRESHOLD_SECONDS;
    }

    function stalenessLabel(ageSeconds as Number) as String? {
        if (ageSeconds < STALE_THRESHOLD_SECONDS) {
            return null;
        }
        if (ageSeconds < 3600) {
            return (ageSeconds / 60).toString() + "m ago";
        }
        return (ageSeconds / 3600).toString() + "h ago";
    }

    function shouldAttachPosition(lastSample as PositionSample?, newSample as PositionSample) as Boolean {
        if (lastSample == null) {
            return true;
        }
        if ((newSample.timestampMs - lastSample.timestampMs) >= HEARTBEAT_MS) {
            return true;
        }
        return distanceMeters(lastSample.lat, lastSample.lng, newSample.lat, newSample.lng) >= MIN_DISPLACEMENT_METERS;
    }
}
