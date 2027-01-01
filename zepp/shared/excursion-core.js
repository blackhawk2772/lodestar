const EARTH_RADIUS_M = 6371000.0;
const CROCKFORD_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const GPS_COURSE_SPEED_THRESHOLD_MPS = 1.39; // ~5 km/h
const STALE_THRESHOLD_SECONDS = 60;

export const EXCURSION_ENDED_MESSAGE = "Excursion ended";
export const MAX_DISPLAY_NAME_CODE_POINTS = 32;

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

export function computeArrowPolygon(cx, cy, radius, relativeBearingDeg) {
  const tipRad = toRadians(relativeBearingDeg - 90.0);
  const backLeftRad = toRadians(relativeBearingDeg + 55.0);
  const backRightRad = toRadians(relativeBearingDeg + 125.0);
  return [
    { x: Math.round(cx + radius * Math.cos(tipRad)), y: Math.round(cy + radius * Math.sin(tipRad)) },
    {
      x: Math.round(cx + radius * 0.7 * Math.cos(backLeftRad)),
      y: Math.round(cy + radius * 0.7 * Math.sin(backLeftRad)),
    },
    { x: Math.round(cx), y: Math.round(cy) },
    {
      x: Math.round(cx + radius * 0.7 * Math.cos(backRightRad)),
      y: Math.round(cy + radius * 0.7 * Math.sin(backRightRad)),
    },
  ];
}

export function formatDistance(meters) {
  const clamped = Math.max(0, meters);
  if (clamped < 10) {
    return "Nearby";
  }
  if (clamped < 100) {
    return `${Math.floor(clamped / 5 + 0.5) * 5} m`;
  }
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

export function selectHybridHeading({ magneticHeadingDeg = 0, gpsCourseDeg = null, speedMps = 0 }) {
  const hasCourse = typeof gpsCourseDeg === "number" && Number.isFinite(gpsCourseDeg);
  const hasSpeed = typeof speedMps === "number" && Number.isFinite(speedMps);
  if (hasCourse && hasSpeed && speedMps >= GPS_COURSE_SPEED_THRESHOLD_MPS) {
    return { headingDeg: normalizeDegrees360(gpsCourseDeg), source: "gps_course" };
  }
  const mag = Number.isFinite(magneticHeadingDeg) ? magneticHeadingDeg : 0;
  return { headingDeg: normalizeDegrees360(mag), source: "magnetometer" };
}

export function evaluateStaleness(serverReceivedAtIso, nowEpochMs) {
  const receivedMs = Date.parse(serverReceivedAtIso);
  if (!Number.isFinite(receivedMs)) {
    return { ageSeconds: 0, isStale: false, label: null };
  }
  const ageSeconds = Math.max(0, Math.floor((nowEpochMs - receivedMs) / 1000));
  if (ageSeconds < STALE_THRESHOLD_SECONDS) {
    return { ageSeconds, isStale: false, label: null };
  }
  const label =
    ageSeconds < 3600
      ? `${Math.floor(ageSeconds / 60)}m ago`
      : `${Math.floor(ageSeconds / 3600)}h ago`;
  return { ageSeconds, isStale: true, label };
}

export function createPositionFilter({
  maxPlausibleSpeedMps = 45.0,
  minTeleportDistanceMeters = 30.0,
  maxConsecutiveRejections = 3,
  defaultAccuracyMeters = 15.0,
  minAccuracyMeters = 3.0,
  maxAccuracyMeters = 150.0,
  stationarySpeedThresholdMps = 0.8,
  stationaryProcessSpeedMps = 0.5,
  defaultMovingProcessSpeedMps = 3.0,
} = {}) {
  let initialized = false;
  let lat = 0;
  let lng = 0;
  let varianceM2 = 0;
  let lastElapsedMs = null;
  let consecutiveRejections = 0;

  function normalizeAccuracy(accuracyMeters) {
    const raw =
      typeof accuracyMeters === "number" && Number.isFinite(accuracyMeters) && accuracyMeters > 0
        ? accuracyMeters
        : defaultAccuracyMeters;
    return Math.min(maxAccuracyMeters, Math.max(minAccuracyMeters, raw));
  }

  function shortestLngDelta(fromLng, toLng) {
    let delta = (toLng - fromLng) % 360.0;
    if (delta > 180.0) delta -= 360.0;
    if (delta <= -180.0) delta += 360.0;
    return delta;
  }

  function wrapLongitude(value) {
    let wrapped = (((value + 180.0) % 360.0) + 360.0) % 360.0 - 180.0;
    if (wrapped === -180.0) wrapped = 180.0;
    return wrapped;
  }

  function initializeTo(sample, sigma, elapsedMs) {
    initialized = true;
    lat = sample.lat;
    lng = sample.lng;
    varianceM2 = sigma * sigma;
    lastElapsedMs = elapsedMs;
    consecutiveRejections = 0;
  }

  return {
    filter(sample) {
      if (!sample || typeof sample.lat !== "number" || typeof sample.lng !== "number") {
        return null;
      }
      const elapsedMs = typeof sample.elapsed_ms === "number" ? sample.elapsed_ms : 0;
      const sigma = normalizeAccuracy(sample.accuracy_m);

      if (!initialized) {
        initializeTo(sample, sigma, elapsedMs);
        return { ...sample };
      }

      const dtSec = Math.max(0, (elapsedMs - lastElapsedMs) / 1000.0);
      if (dtSec > 0) {
        const jumpMeters = distanceMeters({ lat, lng }, sample);
        if (jumpMeters >= minTeleportDistanceMeters && jumpMeters / dtSec > maxPlausibleSpeedMps) {
          consecutiveRejections += 1;
          if (consecutiveRejections < maxConsecutiveRejections) {
            return null;
          }
          initializeTo(sample, sigma, elapsedMs);
          return { ...sample };
        }
      }

      consecutiveRejections = 0;

      const rawSpeed = sample.speed_mps;
      let qMps;
      if (typeof rawSpeed === "number" && Number.isFinite(rawSpeed) && rawSpeed < stationarySpeedThresholdMps) {
        qMps = stationaryProcessSpeedMps;
      } else {
        const movingSpeed =
          typeof rawSpeed === "number" && Number.isFinite(rawSpeed) && rawSpeed >= 0
            ? rawSpeed
            : defaultMovingProcessSpeedMps;
        qMps = Math.max(movingSpeed, defaultMovingProcessSpeedMps);
      }

      varianceM2 += dtSec * qMps * qMps;
      const r = sigma * sigma;
      const gain = varianceM2 / (varianceM2 + r);
      lat += gain * (sample.lat - lat);
      lng = wrapLongitude(lng + gain * shortestLngDelta(lng, sample.lng));
      varianceM2 = (1.0 - gain) * varianceM2;
      lastElapsedMs = elapsedMs;

      return { ...sample, lat, lng };
    },
    reset() {
      initialized = false;
      lat = 0;
      lng = 0;
      varianceM2 = 0;
      lastElapsedMs = null;
      consecutiveRejections = 0;
    },
  };
}

export function createWatchCadence({
  activeIntervalMs = 12000,
  backgroundIntervalMs = 45000,
  minDisplacementMeters = 3.0,
  heartbeatMs = 30000,
} = {}) {
  let lastPosition = null;
  let lastElapsedMs = null;

  return {
    getIntervalMs(isBackgrounded = false) {
      return isBackgrounded ? backgroundIntervalMs : activeIntervalMs;
    },
    shouldAttachPosition(position, elapsedMs) {
      if (!position) return false;
      if (lastPosition === null || lastElapsedMs === null) {
        lastPosition = position;
        lastElapsedMs = elapsedMs;
        return true;
      }
      const elapsed = Math.max(0, elapsedMs - lastElapsedMs);
      if (elapsed >= heartbeatMs || distanceMeters(lastPosition, position) >= minDisplacementMeters) {
        lastPosition = position;
        lastElapsedMs = elapsedMs;
        return true;
      }
      return false;
    },
    reset() {
      lastPosition = null;
      lastElapsedMs = null;
    },
  };
}

export const ALLOWED_ACTIVITY_SPORTS = ["Hiking", "Cycling", "Running", "Generic"];

export function resolveOnboardingAction({ displayName = "", joinCode = "" } = {}) {
  const cleanName = normalizeDisplayName(displayName);
  if (!cleanName) {
    return { ok: false, error: "Display name must be 1-32 characters." };
  }
  const rawCode = typeof joinCode === "string" ? joinCode.trim() : "";
  if (!rawCode) {
    return { ok: true, mode: "CREATE", displayName: cleanName, joinCode: null };
  }
  const cleanCode = normalizeJoinCode(rawCode);
  if (!cleanCode) {
    return { ok: false, error: "Join code must be 6 Crockford Base32 characters." };
  }
  return { ok: true, mode: "JOIN", displayName: cleanName, joinCode: cleanCode };
}

export function createActivityRecorderState({
  recordActivity = false,
  activitySport = "Hiking",
} = {}) {
  const enabled = Boolean(recordActivity);
  const sport = ALLOWED_ACTIVITY_SPORTS.includes(activitySport) ? activitySport : "Hiking";
  let isRecording = false;
  let hasData = false;

  function stopAndAutoSave() {
    if (!enabled || !isRecording || !hasData) {
      isRecording = false;
      hasData = false;
      return "NONE";
    }
    isRecording = false;
    hasData = false;
    return "AUTO_SAVE";
  }

  return {
    get enabled() {
      return enabled;
    },
    get sport() {
      return sport;
    },
    get isRecording() {
      return isRecording;
    },
    get hasData() {
      return hasData;
    },
    start() {
      if (!enabled) return "DISABLED";
      isRecording = true;
      hasData = false;
      return "STARTED";
    },
    recordPoint() {
      if (enabled && isRecording) {
        hasData = true;
      }
    },
    onManualExit() {
      if (enabled && isRecording && hasData) {
        return "PROMPT_SAVE_RESUME_DISCARD";
      }
      return "EXIT_NOW";
    },
    onExitChoice(choice) {
      if (choice === "resume") return "RESUME";
      if (choice === "save") {
        isRecording = false;
        hasData = false;
        return "SAVE";
      }
      isRecording = false;
      hasData = false;
      return "DISCARD";
    },
    onLeave: stopAndAutoSave,
    onExcursionEnded: stopAndAutoSave,
    onForcedTermination: stopAndAutoSave,
  };
}

export function createExcursionEngine({
  nowEpochMsProvider = () => Date.now(),
  cadence = createWatchCadence(),
} = {}) {
  let active = null;
  let revision = null;
  let isPaused = false;
  let excursionEnded = false;
  let errorMessage = null;
  let participants = [];
  let positions = {};
  let selfPosition = null;
  let magneticHeadingDeg = 0;
  let lastGpsCourseDeg = null;
  let lastSpeedMps = 0;
  let focusedTargetId = null;
  let hasExplicitSelection = false;
  let isBackgrounded = false;

  function computeHeading() {
    return selectHybridHeading({
      magneticHeadingDeg,
      gpsCourseDeg: lastGpsCourseDeg,
      speedMps: lastSpeedMps,
    });
  }

  function computeTargets(nowMs) {
    if (!active || isPaused) return [];
    const heading = computeHeading();
    return participants
      .filter((p) => p.participant_id !== active.participant_id)
      .map((p) => {
        const pos = positions[p.participant_id] || null;
        const dist = selfPosition && pos ? distanceMeters(selfPosition, pos) : null;
        const bearing = selfPosition && pos ? bearingDegrees(selfPosition, pos) : null;
        const relBearing =
          bearing !== null ? relativeBearingDegrees(bearing, heading.headingDeg) : null;
        const elev = selfPosition && pos ? elevationDeltaMeters(selfPosition, pos) : null;
        const stale = pos ? evaluateStaleness(pos.server_received_at, nowMs) : null;
        return {
          targetId: p.participant_id,
          displayName: p.display_name,
          isHost: Boolean(p.is_host),
          distanceMeters: dist,
          distanceLabel: dist !== null ? formatDistance(dist) : null,
          bearingDeg: bearing,
          relativeBearingDeg: relBearing,
          elevationDeltaMeters: elev,
          elevationLabel: elev !== null ? formatElevationDelta(elev) : null,
          isStale: stale ? stale.isStale : false,
          stalenessLabel: stale ? stale.label : null,
          isFocused: false,
        };
      });
  }

  function resolveFocus(targets) {
    if (isPaused || targets.length === 0) {
      hasExplicitSelection = false;
      focusedTargetId = null;
      return null;
    }
    if (hasExplicitSelection && focusedTargetId) {
      const match = targets.find((t) => t.targetId === focusedTargetId);
      if (match) return match.targetId;
      hasExplicitSelection = false;
    }
    const withDistance = targets.filter((t) => t.distanceMeters !== null);
    if (withDistance.length > 0) {
      withDistance.sort((a, b) => a.distanceMeters - b.distanceMeters);
      focusedTargetId = withDistance[0].targetId;
      return focusedTargetId;
    }
    focusedTargetId = targets[0].targetId;
    return focusedTargetId;
  }

  function clearActive(ended, errMsg) {
    active = null;
    revision = null;
    isPaused = false;
    participants = [];
    positions = {};
    selfPosition = null;
    focusedTargetId = null;
    hasExplicitSelection = false;
    excursionEnded = ended;
    errorMessage = errMsg;
    cadence.reset();
  }

  return {
    setActiveExcursion(data) {
      active = {
        excursion_id: data.excursion_id,
        participant_id: data.participant_id,
        join_code: data.join_code || null,
        session_token: data.session_token,
        expires_at: data.expires_at || null,
      };
      revision = null;
      isPaused = false;
      excursionEnded = false;
      errorMessage = null;
      participants = [];
      positions = {};
      focusedTargetId = null;
      hasExplicitSelection = false;
      cadence.reset();
    },
    getCredentials() {
      if (!active) return null;
      return {
        excursion_id: active.excursion_id,
        session_token: active.session_token,
      };
    },
    getPollIntervalMs() {
      return cadence.getIntervalMs(isBackgrounded);
    },
    setBackgrounded(bg) {
      isBackgrounded = Boolean(bg);
    },
    onMagneticHeading(headingDeg) {
      if (typeof headingDeg === "number" && Number.isFinite(headingDeg)) {
        magneticHeadingDeg = headingDeg;
      }
    },
    onPosition(position) {
      selfPosition = {
        lat: position.lat,
        lng: position.lng,
        alt_m: typeof position.alt_m === "number" ? position.alt_m : undefined,
        heading_deg: typeof position.heading_deg === "number" ? position.heading_deg : undefined,
        accuracy_m: typeof position.accuracy_m === "number" ? position.accuracy_m : undefined,
        recorded_at: position.recorded_at || new Date(nowEpochMsProvider()).toISOString(),
        elapsed_ms: typeof position.elapsed_ms === "number" ? position.elapsed_ms : nowEpochMsProvider(),
      };
      if (typeof position.speed_mps === "number" && Number.isFinite(position.speed_mps)) {
        lastSpeedMps = position.speed_mps;
      }
      if (typeof position.heading_deg === "number" && Number.isFinite(position.heading_deg)) {
        lastGpsCourseDeg = position.heading_deg;
      }
    },
    buildSyncRequest(elapsedMs = nowEpochMsProvider()) {
      const req = {
        v: 1,
        is_paused: isPaused,
        since_revision: revision,
      };
      if (!isPaused && selfPosition && cadence.shouldAttachPosition(selfPosition, elapsedMs)) {
        const pos = {
          lat: selfPosition.lat,
          lng: selfPosition.lng,
          recorded_at: selfPosition.recorded_at,
        };
        if (selfPosition.alt_m !== undefined) pos.alt_m = selfPosition.alt_m;
        if (selfPosition.heading_deg !== undefined) pos.heading_deg = selfPosition.heading_deg;
        if (selfPosition.accuracy_m !== undefined) pos.accuracy_m = selfPosition.accuracy_m;
        req.position = pos;
      }
      return req;
    },
    applySyncResponse(resp) {
      if (!active || !resp) return;
      revision = resp.revision;
      if (resp.expires_at) {
        active.expires_at = resp.expires_at;
      }
      if (resp.unchanged) return;
      if (resp.join_code) {
        active.join_code = resp.join_code;
      }
      if (Array.isArray(resp.participants)) {
        participants = resp.participants;
      }
      if (isPaused) {
        positions = {};
      } else if (Array.isArray(resp.positions)) {
        const nextPos = {};
        for (const p of resp.positions) {
          nextPos[p.target_id] = p;
        }
        positions = nextPos;
      }
      errorMessage = null;
    },
    applySyncError(err) {
      if (!err) return;
      if (err.status === 404) {
        clearActive(true, EXCURSION_ENDED_MESSAGE);
      } else if (err.status === 401) {
        clearActive(false, "Unauthorized — rejoin Excursion");
      } else {
        errorMessage = err.error || "Network error — retrying";
      }
    },
    togglePause() {
      if (!active) return isPaused;
      isPaused = !isPaused;
      if (isPaused) {
        positions = {};
        focusedTargetId = null;
        hasExplicitSelection = false;
      }
      return isPaused;
    },
    selectTarget(targetId) {
      if (!active || isPaused) return false;
      const exists = participants.some(
        (p) => p.participant_id === targetId && p.participant_id !== active.participant_id,
      );
      if (!exists) return false;
      focusedTargetId = targetId;
      hasExplicitSelection = true;
      return true;
    },
    leave() {
      clearActive(false, null);
    },
    getViewState() {
      const nowMs = nowEpochMsProvider();
      const rawTargets = computeTargets(nowMs);
      const nextFocusedId = resolveFocus(rawTargets);
      const targets = rawTargets.map((t) => ({
        ...t,
        isFocused: t.targetId === nextFocusedId,
      }));
      const isSelfHost = active
        ? participants.some((p) => p.participant_id === active.participant_id && p.is_host)
        : false;
      const heading = computeHeading();
      return {
        active: active !== null,
        shouldPoll: active !== null && !excursionEnded,
        excursionEnded,
        errorMessage,
        isPaused,
        isSelfHost,
        joinCode: active ? active.join_code : null,
        formattedJoinCode: active && active.join_code ? formatJoinCode(active.join_code) : "",
        expiresAt: active ? active.expires_at : null,
        revision,
        headingDeg: heading.headingDeg,
        headingSource: heading.source,
        targets,
        focusedTarget: targets.find((t) => t.isFocused) || null,
      };
    },
  };
}
