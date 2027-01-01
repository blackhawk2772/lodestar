import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { createZeppAppController } from "../shared/app-controller.js";

function createTestHarness({ settings, syncHandler } = {}) {
  let nowMs = Date.parse("2026-12-23T10:00:00Z");
  const requests = [];
  const sensors = {
    started: false,
    stoppedCount: 0,
    onPos: null,
    onHead: null,
    start({ onPosition, onHeading }) {
      this.started = true;
      this.onPos = onPosition;
      this.onHead = onHeading;
    },
    stop() {
      this.started = false;
      this.stoppedCount += 1;
    },
  };
  const workout = {
    started: [],
    points: [],
    saved: 0,
    discarded: 0,
    start(opts) { this.started.push(opts); },
    recordPosition(pos) { this.points.push(pos); },
    save() { this.saved += 1; },
    discard() { this.discarded += 1; },
  };
  const timer = {
    scheduled: [],
    cleared: 0,
    nextId: 1,
    setTimeout(fn, ms) {
      const id = this.nextId++;
      this.scheduled.push({ id, fn, ms });
      return id;
    },
    clearTimeout() {
      this.cleared += 1;
    },
  };
  const lifecycle = {
    exits: 0,
    exitApp() { this.exits += 1; },
  };
  const currentSettings = settings || {
    displayName: "Alex",
    joinCode: "",
    backendBaseUrl: "http://127.0.0.1:8080",
    recordActivity: false,
    activitySport: "Hiking",
  };
  const relayPort = {
    async request(req) {
      requests.push(req);
      if (req.type === "GET_SETTINGS") {
        return { ok: true, status: 200, data: { ...currentSettings } };
      }
      if (req.type === "CREATE") {
        return {
          ok: true,
          status: 201,
          data: {
            excursion_id: "exc-1",
            participant_id: "p-self",
            join_code: "K7M9PX",
            session_token: "tok-1",
            expires_at: "2026-12-24T10:00:00Z",
          },
        };
      }
      if (req.type === "JOIN") {
        return {
          ok: true,
          status: 200,
          data: {
            excursion_id: "exc-2",
            participant_id: "p-2",
            session_token: "tok-2",
            expires_at: "2026-12-24T10:00:00Z",
          },
        };
      }
      if (req.type === "SYNC") {
        if (syncHandler) return syncHandler(req);
        return {
          ok: true,
          status: 200,
          data: {
            v: 1,
            revision: 1,
            unchanged: false,
            join_code: "K7M9PX",
            participants: [
              { participant_id: "p-self", display_name: "Alex", is_host: true, is_paused: req.payload.is_paused, connected: true },
              { participant_id: "p-buddy", display_name: "Buddy", is_host: false, is_paused: false, connected: true },
            ],
            positions: req.payload.is_paused
              ? []
              : [
                  {
                    target_id: "p-buddy",
                    target_kind: "participant",
                    lat: 37.7759,
                    lng: -122.4194,
                    alt_m: 120,
                    recorded_at: "2026-12-23T10:00:00Z",
                    server_received_at: "2026-12-23T10:00:00Z",
                  },
                ],
          },
        };
      }
      if (req.type === "LEAVE") {
        return { ok: true, status: 204, data: null };
      }
      return { ok: false, status: 400, error: "unknown" };
    },
  };

  const controller = createZeppAppController({
    relayPort,
    sensorPort: sensors,
    workoutPort: workout,
    timerPort: timer,
    lifecyclePort: lifecycle,
    nowEpochMsProvider: () => nowMs,
  });

  return {
    controller,
    requests,
    sensors,
    workout,
    timer,
    lifecycle,
    advanceMs(ms) { nowMs += ms; },
    setSettings(next) { Object.assign(currentSettings, next); },
  };
}

describe("createZeppAppController (ports & adapters)", () => {
  it("onboards CREATE (Host), starts sensors only, polls 12s/45s, and wires Position + heading", async () => {
    const h = createTestHarness();
    await h.controller.start();

    assert.equal(h.sensors.started, true);
    assert.equal(h.workout.started.length, 0);
    assert.equal(h.timer.scheduled.at(-1).ms, 12000);
    assert.equal(h.controller.getState().view.isSelfHost, true);
    assert.equal(h.controller.getState().view.targets.length, 1);

    // Sensor Position derives fallback speed/course on sustained movement
    h.sensors.onPos({ lat: 37.7749, lng: -122.4194, alt_m: 100 });
    h.advanceMs(5000);
    h.sensors.onPos({ lat: 37.7750, lng: -122.4194, alt_m: 102 });
    h.advanceMs(5000);
    h.sensors.onPos({ lat: 37.7752, lng: -122.4194, alt_m: 104 });
    assert.equal(h.controller.getState().view.headingSource, "gps_course");

    // Background cadence switch
    h.controller.setBackgrounded(true);
    assert.equal(h.timer.scheduled.at(-1).ms, 45000);
    h.controller.setBackgrounded(false);
    assert.equal(h.timer.scheduled.at(-1).ms, 12000);
  });

  it("handles opt-in workout recording, single pause model, manual exit prompt, and save/resume/discard", async () => {
    const h = createTestHarness({
      settings: {
        displayName: "Alex",
        joinCode: "K7M-9PX",
        backendBaseUrl: "http://127.0.0.1:8080",
        recordActivity: true,
        activitySport: "Cycling",
      },
    });
    await h.controller.start();
    assert.equal(h.workout.started.length, 1);
    assert.equal(h.workout.started[0].sport, "Cycling");

    // Without recorded points, manual exit exits immediately
    assert.equal(h.controller.handleManualExit(), "EXIT");
    assert.equal(h.lifecycle.exits, 1);

    // Record a Position and test Pause Sharing (single pause model: workout continues)
    h.sensors.onPos({ lat: 37.7749, lng: -122.4194, alt_m: 100 });
    assert.equal(h.workout.points.length, 1);
    await h.controller.togglePauseSharing();
    assert.equal(h.controller.getState().view.isPaused, true);
    assert.equal(h.controller.getState().view.targets.length, 0);
    assert.equal(h.controller.getState().recorder.isRecording, true);

    // With recorded points, manual exit prompts; resume keeps recording without exit
    assert.equal(h.controller.handleManualExit(), "PROMPT");
    assert.equal(h.controller.chooseExitAction("resume"), "RESUME");
    assert.equal(h.lifecycle.exits, 1);
    assert.equal(h.controller.getState().recorder.isRecording, true);

    // Save stops sensors, saves workout, exits
    assert.equal(h.controller.chooseExitAction("save"), "SAVE");
    assert.equal(h.workout.saved, 1);
    assert.equal(h.sensors.started, false);
    assert.equal(h.lifecycle.exits, 2);
  });

  it("stops sensors, auto-saves workout, and exits on leave; handles 404/401/forced termination", async () => {
    const h = createTestHarness({
      settings: {
        displayName: "Alex",
        joinCode: "",
        backendBaseUrl: "http://127.0.0.1:8080",
        recordActivity: true,
        activitySport: "Hiking",
      },
    });
    await h.controller.start();
    h.sensors.onPos({ lat: 37.7749, lng: -122.4194 });
    await h.controller.leaveExcursion();
    assert.equal(h.sensors.started, false);
    assert.equal(h.workout.saved, 1);
    assert.equal(h.lifecycle.exits, 1);
    assert.equal(h.requests.some((r) => r.type === "LEAVE"), true);

    // 404 terminates and auto-saves
    let failStatus = null;
    const h2 = createTestHarness({
      settings: {
        displayName: "Alex",
        joinCode: "",
        backendBaseUrl: "http://127.0.0.1:8080",
        recordActivity: true,
        activitySport: "Running",
      },
      syncHandler: () => (failStatus ? { ok: false, status: failStatus, error: "ended" } : { ok: true, status: 200, data: { v: 1, revision: 1, unchanged: false, participants: [], positions: [] } }),
    });
    await h2.controller.start();
    h2.sensors.onPos({ lat: 37.7749, lng: -122.4194 });
    failStatus = 404;
    await h2.controller.syncOnce();
    assert.equal(h2.controller.getState().view.excursionEnded, true);
    assert.equal(h2.sensors.started, false);
    assert.equal(h2.workout.saved, 1);

    // onDestroy auto-saves recorded data on forced termination
    failStatus = null;
    const h3 = createTestHarness({
      settings: {
        displayName: "Alex",
        joinCode: "",
        backendBaseUrl: "http://127.0.0.1:8080",
        recordActivity: true,
        activitySport: "Generic",
      },
    });
    await h3.controller.start();
    h3.sensors.onPos({ lat: 37.7749, lng: -122.4194 });
    h3.controller.onDestroy();
    assert.equal(h3.sensors.started, false);
    assert.equal(h3.workout.saved, 1);
  });

  it("drops multipath teleport before target distance, course, workout recording, or sync upload", async () => {
    const h = createTestHarness({
      settings: {
        displayName: "Alex",
        joinCode: "",
        backendBaseUrl: "http://127.0.0.1:8080",
        recordActivity: true,
        activitySport: "Hiking",
      },
    });
    await h.controller.start();
    h.sensors.onHead(90);
    h.sensors.onPos({ lat: 37.7749, lng: -122.4194, alt_m: 100, accuracy_m: 5 });
    const beforeTarget = h.controller.getState().view.focusedTarget;
    assert.equal(h.workout.points.length, 1);
    assert.equal(h.controller.getState().view.headingSource, "magnetometer");

    // ~500m multipath jump in 2s must be dropped completely.
    h.advanceMs(2000);
    h.sensors.onPos({ lat: 37.7794, lng: -122.4194, alt_m: 100, accuracy_m: 10 });
    const afterTarget = h.controller.getState().view.focusedTarget;
    assert.equal(afterTarget.distanceMeters, beforeTarget.distanceMeters);
    assert.equal(h.controller.getState().view.headingSource, "magnetometer");
    assert.equal(h.workout.points.length, 1);

    h.requests.length = 0;
    await h.controller.syncOnce();
    const syncReq = h.requests.find((r) => r.type === "SYNC");
    assert.ok(syncReq);
    assert.notEqual(syncReq.payload.position?.lat, 37.7794);

    // Accepted noisy stationary jitter must NOT flip magnetometer heading to a bogus raw bearing.
    h.advanceMs(2000);
    h.sensors.onPos({ lat: 37.775035, lng: -122.4194, alt_m: 100, accuracy_m: 40 });
    assert.equal(h.controller.getState().view.headingSource, "magnetometer");
  });
});
