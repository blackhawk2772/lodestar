import {
  PositionFilter,
  bearingDegrees,
  buildJoinShareUrl,
  distanceMeters,
  elevationDeltaMeters,
  evaluateStaleness,
  extractJoinCodeFromPath,
  formatDistance,
  formatElevationDelta,
  formatJoinCode,
  normalizeDisplayName,
  normalizeJoinCode,
  relativeBearingDegrees,
  selectDisplayTarget,
  selectHybridHeading,
} from "/web/core.js";

const SESSION_KEY = "lodestar_web_session";
const NAME_KEY = "lodestar_display_name";
const ACTIVE_SYNC_MS = 5000;
const HIDDEN_SYNC_MS = 20000;
const SVG_NS = "http://www.w3.org/2000/svg";

const el = (id) => document.getElementById(id);

const ui = {
  onboardingView: el("onboarding-view"),
  onboardingForm: el("onboarding-form"),
  modeJoin: el("mode-join"),
  modeStart: el("mode-start"),
  displayName: el("display-name"),
  joinCodeField: el("join-code-field"),
  joinCode: el("join-code"),
  onboardingError: el("onboarding-error"),
  submitBtn: el("submit-btn"),

  compassView: el("compass-view"),
  activeJoinCode: el("active-join-code"),
  shareBtn: el("share-btn"),
  pauseBtn: el("pause-btn"),
  leaveBtn: el("leave-btn"),
  compassPermissionBanner: el("compass-permission-banner"),
  enableCompassBtn: el("enable-compass-btn"),
  pausedBanner: el("paused-banner"),
  compassError: el("compass-error"),
  cardinalRing: el("cardinal-ring"),
  targetPips: el("target-pips"),
  arrowGroup: el("arrow-group"),
  compassArrow: el("compass-arrow"),
  headingSourcePill: el("heading-source-pill"),
  targetName: el("target-name"),
  targetStatus: el("target-status"),
  targetDistance: el("target-distance"),
  targetElevation: el("target-elevation"),
  gpsAccuracy: el("gps-accuracy"),
  participantCount: el("participant-count"),
  participantList: el("participant-list"),
  hostControls: el("host-controls"),
  rotateCodeBtn: el("rotate-code-btn"),
  extendBtn: el("extend-btn"),
  endRequestBtn: el("end-request-btn"),
  confirmEndRow: el("confirm-end-row"),
  endConfirmBtn: el("end-confirm-btn"),
  endCancelBtn: el("end-cancel-btn"),
  toast: el("toast"),
};

const state = {
  mode: "join",
  session: null, // { excursion_id, participant_id, session_token, join_code }
  revision: 0,
  participants: [],
  positionsById: new Map(),
  hostParticipantId: null,
  isPaused: false,
  focusedParticipantId: null,
  selfPosition: null,
  magneticHeadingDeg: null,
  smoothedHeadingDeg: null,
  gpsCourseDeg: null,
  speedMps: 0,
  orientationActive: false,
  orientationNeedsPermission: false,
  geoWatchId: null,
  syncTimerId: null,
  renderTimerId: null,
  syncInFlight: false,
  wakeLock: null,
  toastTimerId: null,
  positionFilter: new PositionFilter(),
};

function showToast(message) {
  ui.toast.textContent = message;
  ui.toast.classList.remove("hidden");
  if (state.toastTimerId) clearTimeout(state.toastTimerId);
  state.toastTimerId = setTimeout(() => ui.toast.classList.add("hidden"), 2400);
}

function setBanner(node, message) {
  if (!message) {
    node.textContent = "";
    node.classList.add("hidden");
    return;
  }
  node.textContent = message;
  node.classList.remove("hidden");
}

function setMode(mode) {
  state.mode = mode === "start" ? "start" : "join";
  const isJoin = state.mode === "join";
  ui.modeJoin.classList.toggle("active", isJoin);
  ui.modeJoin.setAttribute("aria-selected", String(isJoin));
  ui.modeStart.classList.toggle("active", !isJoin);
  ui.modeStart.setAttribute("aria-selected", String(!isJoin));
  ui.joinCodeField.classList.toggle("hidden", !isJoin);
  ui.submitBtn.textContent = isJoin ? "Join Excursion" : "Start Excursion";
  setBanner(ui.onboardingError, "");
}

function saveSession(session) {
  state.session = session;
  try {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(session));
  } catch {
    // Ignore storage quota / privacy mode failures.
  }
}

function loadSession() {
  try {
    const raw = sessionStorage.getItem(SESSION_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (parsed && parsed.excursion_id && parsed.participant_id && parsed.session_token) {
      return parsed;
    }
  } catch {
    // Ignore malformed sessionStorage.
  }
  return null;
}

function clearSession() {
  state.session = null;
  state.revision = 0;
  state.participants = [];
  state.positionsById = new Map();
  state.hostParticipantId = null;
  state.isPaused = false;
  state.focusedParticipantId = null;
  state.selfPosition = null;
  state.positionFilter.reset();
  try {
    sessionStorage.removeItem(SESSION_KEY);
  } catch {
    // Ignore.
  }
}

async function apiJson(path, { method = "POST", body = null, token = null } = {}) {
  const headers = {};
  if (body !== null) headers["Content-Type"] = "application/json";
  if (token) headers.Authorization = `Bearer ${token}`;
  const resp = await fetch(path, {
    method,
    headers,
    body: body !== null ? JSON.stringify(body) : undefined,
    cache: "no-store",
  });
  let data = null;
  const text = await resp.text();
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = null;
    }
  }
  return { ok: resp.ok, status: resp.status, data };
}

function smoothAngleDeg(prev, next, alpha = 0.25) {
  if (prev === null || !Number.isFinite(prev)) return next;
  let delta = ((next - prev + 540) % 360) - 180;
  return (prev + alpha * delta + 360) % 360;
}

function handleOrientation(event) {
  let heading = null;
  if (typeof event.webkitCompassHeading === "number" && Number.isFinite(event.webkitCompassHeading)) {
    heading = event.webkitCompassHeading;
  } else if (event.absolute === true && typeof event.alpha === "number" && Number.isFinite(event.alpha)) {
    heading = (360 - event.alpha) % 360;
  } else if (typeof event.alpha === "number" && Number.isFinite(event.alpha) && state.magneticHeadingDeg === null) {
    heading = (360 - event.alpha) % 360;
  }
  if (heading === null) return;
  state.orientationActive = true;
  state.orientationNeedsPermission = false;
  state.magneticHeadingDeg = heading;
  state.smoothedHeadingDeg = smoothAngleDeg(state.smoothedHeadingDeg, heading);
  ui.compassPermissionBanner.classList.add("hidden");
  renderCompass();
}

function startOrientationListeners() {
  window.addEventListener("deviceorientationabsolute", handleOrientation, true);
  window.addEventListener("deviceorientation", handleOrientation, true);
}

function stopOrientationListeners() {
  window.removeEventListener("deviceorientationabsolute", handleOrientation, true);
  window.removeEventListener("deviceorientation", handleOrientation, true);
}

async function requestCompassPermissionIfNeeded() {
  if (
    typeof DeviceOrientationEvent !== "undefined" &&
    typeof DeviceOrientationEvent.requestPermission === "function"
  ) {
    try {
      const result = await DeviceOrientationEvent.requestPermission();
      if (result === "granted") {
        state.orientationNeedsPermission = false;
        ui.compassPermissionBanner.classList.add("hidden");
        startOrientationListeners();
      } else {
        state.orientationNeedsPermission = true;
        ui.compassPermissionBanner.classList.remove("hidden");
      }
    } catch {
      state.orientationNeedsPermission = true;
      ui.compassPermissionBanner.classList.remove("hidden");
    }
  } else {
    startOrientationListeners();
  }
}

function startGeolocation() {
  if (!navigator.geolocation) {
    setBanner(ui.compassError, "Geolocation is not supported in this browser.");
    return;
  }
  stopGeolocation();
  state.geoWatchId = navigator.geolocation.watchPosition(
    (pos) => {
      const { latitude, longitude, altitude, heading, speed, accuracy } = pos.coords;
      const filtered = state.positionFilter.update({
        lat: latitude,
        lng: longitude,
        alt_m: typeof altitude === "number" && Number.isFinite(altitude) ? altitude : null,
        heading_deg: typeof heading === "number" && Number.isFinite(heading) && heading >= 0 && heading <= 360 ? heading : null,
        accuracy_m: typeof accuracy === "number" && Number.isFinite(accuracy) ? accuracy : null,
        recorded_at: new Date(pos.timestamp || Date.now()).toISOString(),
        timestampMs: pos.timestamp || Date.now(),
      });
      if (!filtered) return;
      state.selfPosition = filtered;
      if (typeof speed === "number" && Number.isFinite(speed) && speed >= 0) {
        state.speedMps = speed;
      }
      if (typeof heading === "number" && Number.isFinite(heading) && heading >= 0 && heading <= 360) {
        state.gpsCourseDeg = heading;
      }
      setBanner(ui.compassError, "");
      renderCompass();
    },
    (err) => {
      if (err.code === 1) {
        setBanner(ui.compassError, "Location permission denied. Allow location access to use the compass.");
      } else {
        setBanner(ui.compassError, "Waiting for GPS fix...");
      }
    },
    { enableHighAccuracy: true, maximumAge: 5000, timeout: 15000 },
  );
}

function stopGeolocation() {
  if (state.geoWatchId !== null && navigator.geolocation) {
    navigator.geolocation.clearWatch(state.geoWatchId);
    state.geoWatchId = null;
  }
}

async function acquireWakeLock() {
  if (!navigator.wakeLock || document.visibilityState !== "visible") return;
  try {
    state.wakeLock = await navigator.wakeLock.request("screen");
    state.wakeLock.addEventListener("release", () => {
      state.wakeLock = null;
    });
  } catch {
    // Wake Lock is best-effort.
  }
}

async function releaseWakeLock() {
  if (state.wakeLock) {
    try {
      await state.wakeLock.release();
    } catch {
      // Ignore.
    }
    state.wakeLock = null;
  }
}

function scheduleNextSync() {
  if (state.syncTimerId) clearTimeout(state.syncTimerId);
  if (!state.session) return;
  const delay = document.visibilityState === "visible" ? ACTIVE_SYNC_MS : HIDDEN_SYNC_MS;
  state.syncTimerId = setTimeout(() => {
    runSync();
  }, delay);
}

function stopTimers() {
  if (state.syncTimerId) {
    clearTimeout(state.syncTimerId);
    state.syncTimerId = null;
  }
  if (state.renderTimerId) {
    clearInterval(state.renderTimerId);
    state.renderTimerId = null;
  }
}

function exitToOnboarding(message = "") {
  stopTimers();
  stopGeolocation();
  stopOrientationListeners();
  releaseWakeLock();
  clearSession();
  ui.compassView.classList.add("hidden");
  ui.onboardingView.classList.remove("hidden");
  ui.confirmEndRow.classList.add("hidden");
  setBanner(ui.compassError, "");
  setBanner(ui.onboardingError, message);
}

async function runSync() {
  if (!state.session || state.syncInFlight) return;
  state.syncInFlight = true;
  try {
    const payload = {
      v: 1,
      is_paused: state.isPaused,
    };
    if (state.revision > 0) {
      payload.since_revision = state.revision;
    }
    if (!state.isPaused && state.selfPosition) {
      const p = state.selfPosition;
      payload.position = {
        lat: p.lat,
        lng: p.lng,
        recorded_at: p.recorded_at || new Date().toISOString(),
      };
      if (typeof p.alt_m === "number") payload.position.alt_m = p.alt_m;
      if (typeof p.heading_deg === "number") payload.position.heading_deg = p.heading_deg;
      if (typeof p.accuracy_m === "number") payload.position.accuracy_m = p.accuracy_m;
    }

    const res = await apiJson(`/v1/excursions/${state.session.excursion_id}/sync`, {
      body: payload,
      token: state.session.session_token,
    });

    if (res.status === 404 || res.status === 401) {
      exitToOnboarding("Excursion ended or expired.");
      return;
    }
    if (!res.ok || !res.data) {
      setBanner(ui.compassError, "Connection issue — retrying shortly.");
      return;
    }

    setBanner(ui.compassError, "");
    const snap = res.data;
    state.revision = snap.revision ?? state.revision;
    if (snap.join_code) {
      state.session.join_code = snap.join_code;
      saveSession(state.session);
    }
    if (!snap.unchanged) {
      if (snap.host_participant_id) {
        state.hostParticipantId = snap.host_participant_id;
      }
      if (Array.isArray(snap.participants)) {
        state.participants = snap.participants;
      }
      const nextPositions = new Map();
      if (Array.isArray(snap.positions)) {
        for (const pos of snap.positions) {
          nextPositions.set(pos.target_id, pos);
        }
      }
      state.positionsById = nextPositions;
    }
    renderCompass();
  } catch {
    setBanner(ui.compassError, "Offline — showing last known Positions.");
  } finally {
    state.syncInFlight = false;
    scheduleNextSync();
  }
}

function enterCompassView() {
  ui.onboardingView.classList.add("hidden");
  ui.compassView.classList.remove("hidden");
  ui.activeJoinCode.textContent = formatJoinCode(state.session.join_code) || "---";
  if (
    typeof DeviceOrientationEvent !== "undefined" &&
    typeof DeviceOrientationEvent.requestPermission === "function" &&
    !state.orientationActive
  ) {
    state.orientationNeedsPermission = true;
    ui.compassPermissionBanner.classList.remove("hidden");
  } else {
    startOrientationListeners();
  }
  startGeolocation();
  acquireWakeLock();
  renderCompass();
  runSync();
  if (state.renderTimerId) clearInterval(state.renderTimerId);
  state.renderTimerId = setInterval(renderCompass, 5000);
}

function renderCompass() {
  if (!state.session) return;
  const nowMs = Date.now();
  const formattedCode = formatJoinCode(state.session.join_code);
  ui.activeJoinCode.textContent = formattedCode || "---";
  ui.pauseBtn.textContent = state.isPaused ? "Resume" : "Pause";
  ui.pauseBtn.classList.toggle("btn-warn", state.isPaused);
  ui.pauseBtn.classList.toggle("btn-secondary", !state.isPaused);
  ui.pausedBanner.classList.toggle("hidden", !state.isPaused);

  const isHost = state.hostParticipantId === state.session.participant_id;
  ui.hostControls.classList.toggle("hidden", !isHost);

  const headingInfo = selectHybridHeading({
    magneticHeadingDeg: state.smoothedHeadingDeg,
    gpsCourseDeg: state.gpsCourseDeg,
    speedMps: state.speedMps,
  });

  if (headingInfo.source === "gps_course") {
    ui.headingSourcePill.textContent = "GPS heading";
  } else if (headingInfo.source === "magnetometer") {
    ui.headingSourcePill.textContent = "Compass heading";
  } else {
    ui.headingSourcePill.textContent = "No compass — walk/ride to orient";
  }

  ui.cardinalRing.setAttribute("transform", `rotate(${(-headingInfo.headingDeg).toFixed(1)} 150 150)`);

  ui.gpsAccuracy.textContent = state.selfPosition
    ? `±${Math.round(state.selfPosition.accuracy_m)} m`
    : "Wait";

  const focused = selectDisplayTarget(
    state.participants,
    state.positionsById,
    state.session.participant_id,
    state.focusedParticipantId,
    state.selfPosition,
  );
  if (focused) {
    state.focusedParticipantId = focused.participant_id;
  }

  // Render target pips around bezel
  while (ui.targetPips.firstChild) {
    ui.targetPips.removeChild(ui.targetPips.firstChild);
  }
  if (!state.isPaused && state.selfPosition) {
    for (const p of state.participants) {
      if (p.participant_id === state.session.participant_id) continue;
      const pos = state.positionsById.get(p.participant_id);
      if (!pos) continue;
      const rel = relativeBearingDegrees(bearingDegrees(state.selfPosition, pos), headingInfo.headingDeg);
      const rad = ((rel - 90) * Math.PI) / 180;
      const cx = 150 + 118 * Math.cos(rad);
      const cy = 150 + 118 * Math.sin(rad);
      const isFocused = focused && p.participant_id === focused.participant_id;
      const staleness = evaluateStaleness(pos.server_received_at, nowMs);

      const dot = document.createElementNS(SVG_NS, "circle");
      dot.setAttribute("cx", cx.toFixed(1));
      dot.setAttribute("cy", cy.toFixed(1));
      dot.setAttribute("r", isFocused ? "8" : "5");
      dot.setAttribute(
        "class",
        isFocused ? "pip pip-focused" : staleness.isStale ? "pip pip-stale" : "pip",
      );
      dot.addEventListener("click", () => {
        state.focusedParticipantId = p.participant_id;
        renderCompass();
      });
      ui.targetPips.appendChild(dot);
    }
  }

  // Render focused Target HUD + main arrow
  if (state.isPaused) {
    ui.targetName.textContent = "Sharing paused";
    ui.targetStatus.textContent = "Paused";
    ui.targetStatus.className = "status-badge stale";
    ui.targetDistance.textContent = "—";
    ui.targetElevation.textContent = "—";
    ui.compassArrow.classList.add("dimmed");
  } else if (!focused) {
    ui.targetName.textContent = "Waiting for friends to join…";
    ui.targetStatus.textContent = "Solo";
    ui.targetStatus.className = "status-badge offline";
    ui.targetDistance.textContent = "—";
    ui.targetElevation.textContent = "—";
    ui.compassArrow.classList.add("dimmed");
  } else {
    ui.targetName.textContent = focused.display_name;
    const pos = state.positionsById.get(focused.participant_id);
    if (focused.is_paused) {
      ui.targetStatus.textContent = "Paused";
      ui.targetStatus.className = "status-badge stale";
      ui.targetDistance.textContent = "—";
      ui.targetElevation.textContent = "—";
      ui.compassArrow.classList.add("dimmed");
    } else if (!pos) {
      ui.targetStatus.textContent = "No GPS";
      ui.targetStatus.className = "status-badge offline";
      ui.targetDistance.textContent = "—";
      ui.targetElevation.textContent = "—";
      ui.compassArrow.classList.add("dimmed");
    } else {
      const staleness = evaluateStaleness(pos.server_received_at, nowMs);
      ui.targetStatus.textContent = staleness.label;
      ui.targetStatus.className = staleness.isStale ? "status-badge stale" : "status-badge";
      if (state.selfPosition) {
        const dist = distanceMeters(state.selfPosition, pos);
        const rel = relativeBearingDegrees(bearingDegrees(state.selfPosition, pos), headingInfo.headingDeg);
        const elev = elevationDeltaMeters(state.selfPosition, pos);
        ui.targetDistance.textContent = formatDistance(dist);
        ui.targetElevation.textContent = elev !== null ? formatElevationDelta(elev) : "—";
        ui.arrowGroup.setAttribute("transform", `rotate(${rel.toFixed(1)} 150 150)`);
        ui.compassArrow.classList.remove("dimmed");
      } else {
        ui.targetDistance.textContent = "Wait GPS";
        ui.targetElevation.textContent = "—";
        ui.compassArrow.classList.add("dimmed");
      }
    }
  }

  // Render Participants list safely using textContent
  ui.participantCount.textContent = String(state.participants.length);
  while (ui.participantList.firstChild) {
    ui.participantList.removeChild(ui.participantList.firstChild);
  }
  for (const p of state.participants) {
    const isSelf = p.participant_id === state.session.participant_id;
    const isFocused = focused && p.participant_id === focused.participant_id;
    const li = document.createElement("li");
    const row = document.createElement("button");
    row.type = "button";
    row.className = "participant-item";
    if (isSelf) row.classList.add("self");
    if (isFocused && !state.isPaused) row.classList.add("focused");
    if (!isSelf) {
      row.addEventListener("click", () => {
        state.focusedParticipantId = p.participant_id;
        renderCompass();
      });
    } else {
      row.disabled = true;
    }

    const meta = document.createElement("span");
    meta.className = "participant-meta";
    const name = document.createElement("span");
    name.className = "participant-name";
    name.textContent = p.display_name;
    meta.appendChild(name);

    if (isSelf) {
      const tag = document.createElement("span");
      tag.className = "tag tag-muted";
      tag.textContent = "You";
      meta.appendChild(tag);
    }
    if (p.is_host) {
      const tag = document.createElement("span");
      tag.className = "tag";
      tag.textContent = "Host";
      meta.appendChild(tag);
    }
    if (p.is_paused) {
      const tag = document.createElement("span");
      tag.className = "tag tag-muted";
      tag.textContent = "Paused";
      meta.appendChild(tag);
    }

    const distSpan = document.createElement("span");
    distSpan.className = "participant-dist";
    if (isSelf) {
      distSpan.textContent = state.isPaused ? "Paused" : "Sharing";
    } else if (state.isPaused || p.is_paused) {
      distSpan.textContent = "—";
    } else {
      const pos = state.positionsById.get(p.participant_id);
      if (pos && state.selfPosition) {
        distSpan.textContent = formatDistance(distanceMeters(state.selfPosition, pos));
      } else {
        distSpan.textContent = "No GPS";
      }
    }

    row.appendChild(meta);
    row.appendChild(distSpan);
    li.appendChild(row);
    ui.participantList.appendChild(li);
  }
}

// Event wiring
ui.modeJoin.addEventListener("click", () => setMode("join"));
ui.modeStart.addEventListener("click", () => setMode("start"));

ui.joinCode.addEventListener("input", () => {
  const cleaned = ui.joinCode.value.toUpperCase().replace(/[^0-9A-Z]/g, "").slice(0, 6);
  ui.joinCode.value = cleaned.length > 3 ? `${cleaned.slice(0, 3)}-${cleaned.slice(3)}` : cleaned;
});

ui.onboardingForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  setBanner(ui.onboardingError, "");
  const name = normalizeDisplayName(ui.displayName.value);
  if (!name) {
    setBanner(ui.onboardingError, "Enter a display name (1–32 characters).");
    return;
  }

  let joinCode = null;
  if (state.mode === "join") {
    joinCode = normalizeJoinCode(ui.joinCode.value);
    if (!joinCode) {
      setBanner(ui.onboardingError, "Enter a valid 6-character join code.");
      return;
    }
  }

  ui.submitBtn.disabled = true;
  // Request iOS compass permission directly inside user click gesture.
  const permPromise = requestCompassPermissionIfNeeded();
  try {
    const endpoint = state.mode === "join" ? "/v1/excursions/join" : "/v1/excursions";
    const body = state.mode === "join" ? { join_code: joinCode, display_name: name } : { display_name: name };
    const res = await apiJson(endpoint, { body });
    await permPromise;

    if (!res.ok || !res.data) {
      const msg = res.data?.error || (res.status === 404 ? "Excursion not found." : "Could not connect.");
      setBanner(ui.onboardingError, msg);
      return;
    }

    try {
      localStorage.setItem(NAME_KEY, name);
    } catch {
      // Ignore.
    }

    saveSession({
      excursion_id: res.data.excursion_id,
      participant_id: res.data.participant_id,
      session_token: res.data.session_token,
      join_code: res.data.join_code || joinCode,
    });
    enterCompassView();
  } catch {
    setBanner(ui.onboardingError, "Network error — please try again.");
  } finally {
    ui.submitBtn.disabled = false;
  }
});

ui.enableCompassBtn.addEventListener("click", () => {
  requestCompassPermissionIfNeeded();
});

ui.shareBtn.addEventListener("click", async () => {
  if (!state.session?.join_code) return;
  const formatted = formatJoinCode(state.session.join_code);
  const url = buildJoinShareUrl(window.location.origin, state.session.join_code);
  const text = `Join my Lodestar Excursion (${formatted})`;
  if (navigator.share) {
    try {
      await navigator.share({ title: "Lodestar Excursion", text, url });
      return;
    } catch {
      // User cancelled or share failed; fall back to clipboard.
    }
  }
  try {
    await navigator.clipboard.writeText(url);
    showToast("Invite link copied");
  } catch {
    showToast(formatted);
  }
});

ui.pauseBtn.addEventListener("click", () => {
  state.isPaused = !state.isPaused;
  if (state.isPaused) {
    state.positionsById = new Map();
  }
  renderCompass();
  runSync();
});

ui.leaveBtn.addEventListener("click", async () => {
  if (!state.session) return;
  const { excursion_id, session_token } = state.session;
  try {
    await apiJson(`/v1/excursions/${excursion_id}/leave`, { token: session_token });
  } catch {
    // Still exit locally even if offline.
  }
  exitToOnboarding();
});

ui.rotateCodeBtn.addEventListener("click", async () => {
  if (!state.session) return;
  const res = await apiJson(`/v1/excursions/${state.session.excursion_id}/rotate-code`, {
    token: state.session.session_token,
  });
  if (res.ok && res.data?.join_code) {
    state.session.join_code = res.data.join_code;
    saveSession(state.session);
    showToast(`New code: ${formatJoinCode(res.data.join_code)}`);
    renderCompass();
  }
});

ui.extendBtn.addEventListener("click", async () => {
  if (!state.session) return;
  const res = await apiJson(`/v1/excursions/${state.session.excursion_id}/extend`, {
    token: state.session.session_token,
  });
  if (res.ok) {
    showToast("Excursion extended +24h");
  }
});

ui.endRequestBtn.addEventListener("click", () => {
  ui.confirmEndRow.classList.remove("hidden");
});

ui.endCancelBtn.addEventListener("click", () => {
  ui.confirmEndRow.classList.add("hidden");
});

ui.endConfirmBtn.addEventListener("click", async () => {
  if (!state.session) return;
  const { excursion_id, session_token } = state.session;
  try {
    await apiJson(`/v1/excursions/${excursion_id}/end`, { token: session_token });
  } catch {
    // Ignore.
  }
  exitToOnboarding("Excursion ended.");
});

document.addEventListener("visibilitychange", () => {
  if (!state.session) return;
  if (document.visibilityState === "visible") {
    acquireWakeLock();
    runSync();
  } else {
    scheduleNextSync();
  }
});

// Boot
(() => {
  try {
    const savedName = localStorage.getItem(NAME_KEY);
    if (savedName) ui.displayName.value = savedName;
  } catch {
    // Ignore.
  }

  const urlCode = extractJoinCodeFromPath(window.location.pathname);
  if (urlCode) {
    setMode("join");
    ui.joinCode.value = urlCode;
  }

  const existing = loadSession();
  if (existing && !urlCode) {
    state.session = existing;
    enterCompassView();
  } else if (existing && urlCode && normalizeJoinCode(existing.join_code) === normalizeJoinCode(urlCode)) {
    state.session = existing;
    enterCompassView();
  }
})();
