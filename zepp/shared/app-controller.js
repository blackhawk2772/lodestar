import {
  bearingDegrees,
  createActivityRecorderState,
  createExcursionEngine,
  createPositionFilter,
  distanceMeters,
  resolveOnboardingAction,
} from "./excursion-core.js";

const DEFAULT_TIMER_PORT = {
  setTimeout: (fn, ms) => setTimeout(fn, ms),
  clearTimeout: (id) => clearTimeout(id),
};

const NOOP_SENSOR_PORT = {
  start() {},
  stop() {},
};

const NOOP_WORKOUT_PORT = {
  start() {},
  recordPosition() {},
  save() {},
  discard() {},
};

const NOOP_LIFECYCLE_PORT = {
  exitApp() {},
};

export function createZeppAppController({
  relayPort,
  sensorPort = NOOP_SENSOR_PORT,
  workoutPort = NOOP_WORKOUT_PORT,
  timerPort = DEFAULT_TIMER_PORT,
  lifecyclePort = NOOP_LIFECYCLE_PORT,
  nowEpochMsProvider = () => Date.now(),
} = {}) {
  const engine = createExcursionEngine({ nowEpochMsProvider });
  const positionFilter = createPositionFilter();
  let recorder = createActivityRecorderState();
  let pollTimerId = null;
  let sensorsActive = false;
  let lastGeoSample = null;
  const listeners = new Set();

  function getState() {
    return {
      view: engine.getViewState(),
      recorder: {
        enabled: recorder.enabled,
        sport: recorder.sport,
        isRecording: recorder.isRecording,
        hasData: recorder.hasData,
      },
    };
  }

  function notify() {
    const snapshot = getState();
    for (const fn of listeners) {
      fn(snapshot);
    }
  }

  function stopPolling() {
    if (pollTimerId !== null) {
      timerPort.clearTimeout(pollTimerId);
      pollTimerId = null;
    }
  }

  function stopSensors() {
    if (sensorsActive) {
      sensorsActive = false;
      sensorPort.stop();
    }
    lastGeoSample = null;
    positionFilter.reset();
  }

  function scheduleNextPoll() {
    stopPolling();
    const view = engine.getViewState();
    if (!view.shouldPoll) return;
    const intervalMs = engine.getPollIntervalMs();
    pollTimerId = timerPort.setTimeout(async () => {
      await syncOnce();
      scheduleNextPoll();
    }, intervalMs);
  }

  function handleSensorPosition(raw) {
    if (!raw || typeof raw.lat !== "number" || typeof raw.lng !== "number") return;
    const nowMs = nowEpochMsProvider();
    const elapsedMs = typeof raw.elapsed_ms === "number" ? raw.elapsed_ms : nowMs;
    const hasExplicitSpeed = typeof raw.speed_mps === "number" && Number.isFinite(raw.speed_mps);
    const hasExplicitHeading = typeof raw.heading_deg === "number" && Number.isFinite(raw.heading_deg);

    const candidate = {
      lat: raw.lat,
      lng: raw.lng,
      alt_m: typeof raw.alt_m === "number" ? raw.alt_m : undefined,
      heading_deg: hasExplicitHeading ? raw.heading_deg : undefined,
      accuracy_m: typeof raw.accuracy_m === "number" ? raw.accuracy_m : undefined,
      speed_mps: hasExplicitSpeed ? raw.speed_mps : undefined,
      recorded_at: raw.recorded_at || new Date(nowMs).toISOString(),
      elapsed_ms: elapsedMs,
    };
    const prevSample = lastGeoSample;
    const filtered = positionFilter.filter(candidate);
    if (!filtered) return;

    // Derive fallback speed and course only from the filtered Position delta so
    // raw jitter cannot inflate Kalman process noise or flip magnetometer heading.
    let speedMps = hasExplicitSpeed ? raw.speed_mps : 0;
    let headingDeg = hasExplicitHeading ? raw.heading_deg : undefined;
    if (prevSample && elapsedMs > prevSample.elapsed_ms) {
      const dtSec = (elapsedMs - prevSample.elapsed_ms) / 1000.0;
      const distM = distanceMeters(prevSample, filtered);
      if (!hasExplicitSpeed) {
        speedMps = distM / dtSec;
      }
      if (!hasExplicitHeading && distM >= 1.0) {
        headingDeg = bearingDegrees(prevSample, filtered);
      }
    }

    const pos = {
      ...filtered,
      speed_mps: speedMps,
      heading_deg: headingDeg,
    };
    lastGeoSample = pos;

    engine.onPosition(pos);
    if (recorder.isRecording) {
      recorder.recordPoint();
      workoutPort.recordPosition(pos);
    }
    notify();
  }

  function handleSensorHeading(headingDeg) {
    engine.onMagneticHeading(headingDeg);
    notify();
  }

  function startSensors() {
    if (sensorsActive) return;
    sensorsActive = true;
    sensorPort.start({
      onPosition: handleSensorPosition,
      onHeading: handleSensorHeading,
    });
  }

  function handleAutoSaveIfRecording() {
    if (recorder.onLeave() === "AUTO_SAVE") {
      workoutPort.save();
    }
  }

  async function syncOnce() {
    const creds = engine.getCredentials();
    if (!creds) return null;
    try {
      const payload = engine.buildSyncRequest(nowEpochMsProvider());
      const resp = await relayPort.request({
        type: "SYNC",
        excursionId: creds.excursion_id,
        sessionToken: creds.session_token,
        payload,
      });
      if (!resp) return null;
      if (!resp.ok) {
        engine.applySyncError(resp);
        if (resp.status === 404) {
          stopPolling();
          stopSensors();
          if (recorder.onExcursionEnded() === "AUTO_SAVE") {
            workoutPort.save();
          }
        } else if (resp.status === 401) {
          stopPolling();
          stopSensors();
          handleAutoSaveIfRecording();
        }
      } else {
        engine.applySyncResponse(resp.data);
      }
      notify();
      return resp;
    } catch {
      engine.applySyncError({ status: 0, error: "Sync retrying" });
      notify();
      return null;
    }
  }

  async function start() {
    try {
      const settingsResp = await relayPort.request({ type: "GET_SETTINGS" });
      if (!settingsResp || !settingsResp.ok || !settingsResp.data) {
        engine.applySyncError({ status: 0, error: "Settings unavailable" });
        notify();
        return;
      }
      const settings = settingsResp.data;
      recorder = createActivityRecorderState({
        recordActivity: settings.recordActivity,
        activitySport: settings.activitySport,
      });
      const action = resolveOnboardingAction({
        displayName: settings.displayName,
        joinCode: settings.joinCode,
      });
      if (!action.ok) {
        engine.applySyncError({ status: 400, error: action.error });
        notify();
        return;
      }
      const onboardResp = await relayPort.request(
        action.mode === "CREATE"
          ? { type: "CREATE", displayName: action.displayName }
          : { type: "JOIN", displayName: action.displayName, joinCode: action.joinCode },
      );
      if (!onboardResp || !onboardResp.ok) {
        engine.applySyncError(onboardResp || { status: 0, error: "Connection unavailable" });
        notify();
        return;
      }
      engine.setActiveExcursion(onboardResp.data);
      if (recorder.start() === "STARTED") {
        workoutPort.start({ sport: recorder.sport });
      }
      startSensors();
      notify();
      await syncOnce();
      scheduleNextPoll();
    } catch {
      engine.applySyncError({ status: 0, error: "Connection unavailable" });
      notify();
    }
  }

  function subscribe(fn) {
    listeners.add(fn);
    return () => listeners.delete(fn);
  }

  function setBackgrounded(bg) {
    engine.setBackgrounded(bg);
    scheduleNextPoll();
  }

  function selectTarget(targetId) {
    const changed = engine.selectTarget(targetId);
    if (changed) notify();
    return changed;
  }

  async function togglePauseSharing() {
    engine.togglePause();
    notify();
    await syncOnce();
  }

  async function leaveExcursion() {
    const creds = engine.getCredentials();
    stopPolling();
    stopSensors();
    handleAutoSaveIfRecording();
    engine.leave();
    notify();
    if (creds) {
      try {
        await relayPort.request({
          type: "LEAVE",
          excursionId: creds.excursion_id,
          sessionToken: creds.session_token,
        });
      } catch {
        // Best-effort leave; local cleanup already completed.
      }
    }
    lifecyclePort.exitApp();
  }

  function handleManualExit() {
    const decision = recorder.onManualExit();
    if (decision === "PROMPT_SAVE_RESUME_DISCARD") {
      return "PROMPT";
    }
    stopPolling();
    stopSensors();
    lifecyclePort.exitApp();
    return "EXIT";
  }

  function chooseExitAction(choice) {
    const outcome = recorder.onExitChoice(choice);
    if (outcome === "RESUME") {
      notify();
      return "RESUME";
    }
    stopPolling();
    stopSensors();
    if (outcome === "SAVE") {
      workoutPort.save();
    } else {
      workoutPort.discard();
    }
    notify();
    lifecyclePort.exitApp();
    return outcome;
  }

  async function onSettingsChanged() {
    stopPolling();
    stopSensors();
    handleAutoSaveIfRecording();
    await start();
  }

  function onDestroy() {
    stopPolling();
    stopSensors();
    if (recorder.onForcedTermination() === "AUTO_SAVE") {
      workoutPort.save();
    }
  }

  return {
    start,
    subscribe,
    getState,
    syncOnce,
    setBackgrounded,
    selectTarget,
    togglePauseSharing,
    leaveExcursion,
    handleManualExit,
    chooseExitAction,
    onSettingsChanged,
    onDestroy,
  };
}
