const EARTH_RADIUS_M = 6371000.0;
const CROCKFORD_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const GPS_COURSE_SPEED_THRESHOLD_MPS = 1.39; // ~5 km/h
const STALE_THRESHOLD_SECONDS = 60;

export const MAX_DISPLAY_NAME_CODE_POINTS = 32;
export const MAX_ACCEPTABLE_ACCURACY_M = 80.0;
export const MAX_TELEPORT_SPEED_MPS = 150.0;
export const TELEPORT_RESET_STREAK = 3;

function toRadians(deg) {
  return (deg * Math.PI) / 180.0;
}

function toDegrees(rad) {
  return (rad * 180.0) / Math.PI;
}

export function normalizeDegrees360(degrees) {
  const mod = degrees % 360.0;
  const pos = mod < 0 ? mod + 360.0 : mod;
  return pos >= 360.0 || Object.is(pos, -0) ? 0 : pos;
}

export function normalizeDisplayName(raw) {
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim();
  if (!trimmed) return null;
  const codePoints = Array.from(trimmed).length;
  return codePoints <= MAX_DISPLAY_NAME_CODE_POINTS ? trimmed : null;
}

export function normalizeJoinCode(raw) {
  if (typeof raw !== "string") return null;
  let out = "";
  for (const ch of raw) {
    if (ch === "-" || /\s/.test(ch)) continue;
    let upper = ch.toUpperCase();
    if (upper === "I" || upper === "L") upper = "1";
    else if (upper === "O") upper = "0";
    if (!CROCKFORD_ALPHABET.includes(upper)) return null;
    out += upper;
  }
  return out.length === 6 ? out : null;
}

export function formatJoinCode(raw) {
  const clean = normalizeJoinCode(raw);
  if (!clean) return "";
  return `${clean.slice(0, 3)}-${clean.slice(3, 6)}`;
}

export function extractJoinCodeFromPath(pathname) {
  if (typeof pathname !== "string") return null;
  const match = pathname.match(/^\/join\/([^/?#]+)\/?$/);
  if (!match) return null;
  let decoded;
  try {
    decoded = decodeURIComponent(match[1]);
  } catch {
    return null;
  }
  const formatted = formatJoinCode(decoded);
  return formatted || null;
}

export function buildJoinShareUrl(origin, joinCode) {
  const clean = normalizeJoinCode(joinCode);
  if (!clean || typeof origin !== "string" || !origin.trim()) return "";
  return `${origin.trim().replace(/\/+$/, "")}/join/${clean}`;
}

export function bearingDegrees(from, to) {
  if (from.lat === to.lat && from.lng === to.lng) return 0;
  if (from.lat >= 90 && to.lat < 90) return 180;
  if (from.lat <= -90 && to.lat > -90) return 0;

  const lat1 = toRadians(from.lat);
  const lat2 = toRadians(to.lat);
  const dLng = toRadians(to.lng - from.lng);

  const y = Math.sin(dLng) * Math.cos(lat2);
  const x =
    Math.cos(lat1) * Math.sin(lat2) -
    Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLng);
  return normalizeDegrees360(toDegrees(Math.atan2(y, x)));
}

export function distanceMeters(from, to) {
  const lat1 = toRadians(from.lat);
  const lat2 = toRadians(to.lat);
  const dLat = toRadians(to.lat - from.lat);
  const dLng = toRadians(to.lng - from.lng);

  const sinLat = Math.sin(dLat / 2);
  const sinLng = Math.sin(dLng / 2);
  const a = Math.min(
    1,
    Math.max(0, sinLat * sinLat + Math.cos(lat1) * Math.cos(lat2) * sinLng * sinLng),
  );
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  return EARTH_RADIUS_M * c;
}

export function elevationDeltaMeters(from, to) {
  if (typeof from?.alt_m !== "number" || typeof to?.alt_m !== "number") {
    return null;
  }
  return to.alt_m - from.alt_m;
}

export function relativeBearingDegrees(targetBearingDeg, deviceHeadingDeg) {
  let delta = (targetBearingDeg - deviceHeadingDeg) % 360.0;
  if (delta > 180.0) delta -= 360.0;
  if (delta <= -180.0) delta += 360.0;
  return Object.is(delta, -0) ? 0 : delta;
}

export function formatDistance(meters) {
  const clamped = Math.max(0, meters);
  if (clamped < 10) return "Nearby";
  if (clamped < 100) return `${Math.floor(clamped / 5 + 0.5) * 5} m`;
  if (clamped < 1000) {
    const rounded = Math.floor(clamped / 10 + 0.5) * 10;
    return rounded >= 1000 ? "1.0 km" : `${rounded} m`;
  }
  const kmTenths = Math.floor(clamped / 100 + 0.5);
  return `${Math.floor(kmTenths / 10)}.${kmTenths % 10} km`;
}

export function formatElevationDelta(deltaMeters) {
  const rounded = Math.round(deltaMeters);
  if (rounded > 0) return `+${rounded} m`;
  if (rounded < 0) return `-${Math.abs(rounded)} m`;
  return "0 m";
}

export function selectHybridHeading({ magneticHeadingDeg = null, gpsCourseDeg = null, speedMps = 0 }) {
  const hasCourse = typeof gpsCourseDeg === "number" && Number.isFinite(gpsCourseDeg);
  const hasSpeed = typeof speedMps === "number" && Number.isFinite(speedMps);
  if (hasCourse && hasSpeed && speedMps >= GPS_COURSE_SPEED_THRESHOLD_MPS) {
    return { headingDeg: normalizeDegrees360(gpsCourseDeg), source: "gps_course" };
  }
  if (typeof magneticHeadingDeg === "number" && Number.isFinite(magneticHeadingDeg)) {
    return { headingDeg: normalizeDegrees360(magneticHeadingDeg), source: "magnetometer" };
  }
  return { headingDeg: 0, source: "none" };
}

export function evaluateStaleness(serverReceivedAtIso, nowEpochMs) {
  const receivedMs = Date.parse(serverReceivedAtIso);
  if (!Number.isFinite(receivedMs)) {
    return { ageSeconds: 0, isStale: false, label: "Live" };
  }
  const ageSeconds = Math.max(0, Math.floor((nowEpochMs - receivedMs) / 1000));
  if (ageSeconds < STALE_THRESHOLD_SECONDS) {
    return { ageSeconds, isStale: false, label: "Live" };
  }
  const label =
    ageSeconds < 3600
      ? `${Math.floor(ageSeconds / 60)}m ago`
      : `${Math.floor(ageSeconds / 3600)}h ago`;
  return { ageSeconds, isStale: true, label };
}

function normalizeLng180(lng) {
  let out = lng;
  while (out > 180) out -= 360;
  while (out < -180) out += 360;
  return out;
}

function shortestLngDelta(fromLng, toLng) {
  let delta = toLng - fromLng;
  if (delta > 180) delta -= 360;
  if (delta < -180) delta += 360;
  return delta;
}

export class PositionFilter {
  constructor() {
    this.reset();
  }

  reset() {
    this._lat = null;
    this._lng = null;
    this._varianceM2 = 0;
    this._lastTimestampMs = null;
    this._rejectedStreak = 0;
  }

  update(sample) {
    if (
      !sample ||
      typeof sample.lat !== "number" ||
      typeof sample.lng !== "number" ||
      !Number.isFinite(sample.lat) ||
      !Number.isFinite(sample.lng)
    ) {
      return null;
    }

    const accuracyM =
      typeof sample.accuracy_m === "number" && Number.isFinite(sample.accuracy_m) && sample.accuracy_m > 0
        ? sample.accuracy_m
        : 20.0;
    if (accuracyM > MAX_ACCEPTABLE_ACCURACY_M) {
      return null;
    }

    const timestampMs =
      typeof sample.timestampMs === "number" && Number.isFinite(sample.timestampMs)
        ? sample.timestampMs
        : Date.now();

    if (this._lat === null || this._lng === null || this._lastTimestampMs === null) {
      this._seed(sample.lat, sample.lng, accuracyM, timestampMs);
      return { ...sample, accuracy_m: accuracyM };
    }

    const dtSec = (timestampMs - this._lastTimestampMs) / 1000.0;
    if (dtSec > 0) {
      const distM = distanceMeters({ lat: this._lat, lng: this._lng }, { lat: sample.lat, lng: sample.lng });
      const speedMps = distM / dtSec;
      if (speedMps > MAX_TELEPORT_SPEED_MPS) {
        this._rejectedStreak += 1;
        if (this._rejectedStreak >= TELEPORT_RESET_STREAK) {
          this._seed(sample.lat, sample.lng, accuracyM, timestampMs);
          return { ...sample, accuracy_m: accuracyM };
        }
        return null;
      }
    }

    this._rejectedStreak = 0;
    // Process noise (~3 m/s typical outdoor motion)
    const processNoiseQ = Math.max(0, dtSec) * 9.0;
    const predictedVar = this._varianceM2 + processNoiseQ;
    const measurementVar = accuracyM * accuracyM;
    const gain = predictedVar / (predictedVar + measurementVar);

    this._lat = this._lat + gain * (sample.lat - this._lat);
    this._lng = normalizeLng180(this._lng + gain * shortestLngDelta(this._lng, sample.lng));
    this._varianceM2 = (1 - gain) * predictedVar;
    this._lastTimestampMs = timestampMs;

    return {
      ...sample,
      lat: this._lat,
      lng: this._lng,
      accuracy_m: Math.sqrt(Math.max(1.0, this._varianceM2)),
    };
  }

  _seed(lat, lng, accuracyM, timestampMs) {
    this._lat = lat;
    this._lng = normalizeLng180(lng);
    this._varianceM2 = accuracyM * accuracyM;
    this._lastTimestampMs = timestampMs;
    this._rejectedStreak = 0;
  }
}

export function selectDisplayTarget(participants, positionsById, selfId, focusedId, selfPos) {
  const peers = (participants || []).filter((p) => p.participant_id !== selfId);
  if (peers.length === 0) return null;

  if (focusedId) {
    const existing = peers.find((p) => p.participant_id === focusedId);
    if (existing) return existing;
  }

  if (selfPos) {
    let best = null;
    let bestDist = Infinity;
    for (const peer of peers) {
      const pos = positionsById.get(peer.participant_id);
      if (!pos) continue;
      const dist = distanceMeters(selfPos, pos);
      if (dist < bestDist) {
        bestDist = dist;
        best = peer;
      }
    }
    if (best) return best;
  }

  const withPos = peers.find((p) => positionsById.has(p.participant_id));
  return withPos || peers[0];
}
