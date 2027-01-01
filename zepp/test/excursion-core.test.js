import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  EXCURSION_ENDED_MESSAGE,
  bearingDegrees,
  computeArrowPolygon,
  createActivityRecorderState,
  createExcursionEngine,
  createPositionFilter,
  createWatchCadence,
  distanceMeters,
  elevationDeltaMeters,
  evaluateStaleness,
  formatDistance,
  formatElevationDelta,
  formatJoinCode,
  normalizeDisplayName,
  normalizeJoinCode,
  relativeBearingDegrees,
  resolveOnboardingAction,
  selectHybridHeading,
} from "../shared/excursion-core.js";

const vectors = JSON.parse(
  readFileSync(new URL("./golden-vectors.json", import.meta.url), "utf8"),
);

describe("Slice 1: pure geospatial, join-code, heading, staleness, and cadence", () => {
  it("normalizes display names per DisplayNameValidator rules", () => {
    for (const row of vectors.displayNames) {
      assert.equal(normalizeDisplayName(row.input), row.expected);
    }
  });

  it("normalizes and formats Crockford Base32 join codes", () => {
    for (const row of vectors.joinCodes) {
      assert.equal(normalizeJoinCode(row.input), row.normalized);
      if (row.normalized !== null) {
        assert.equal(formatJoinCode(row.input), row.formatted);
      }
    }
  });

  it("computes bearing, distance, elevation delta, and labels from golden Positions", () => {
    for (const v of vectors.vectors) {
      assert.ok(Math.abs(bearingDegrees(v.from, v.to) - v.expectedBearingDeg) < 0.5);
      assert.ok(Math.abs(distanceMeters(v.from, v.to) - v.expectedDistanceM) < 1.0);
      assert.equal(elevationDeltaMeters(v.from, v.to), v.expectedElevationDeltaM);
      assert.equal(formatDistance(v.expectedDistanceM), v.expectedDistanceLabel);
      assert.equal(formatElevationDelta(v.expectedElevationDeltaM), v.expectedElevationLabel);
    }
    assert.equal(elevationDeltaMeters({ lat: 0, lng: 0 }, { lat: 0, lng: 0, alt_m: 10 }), null);
    for (const row of vectors.distanceLabels) {
      assert.equal(formatDistance(row.meters), row.expected, `formatDistance(${row.meters})`);
    }
    assert.equal(formatElevationDelta(-12.6), "-13 m");
  });

  it("computes shortest-arc signed relative bearing and arrow polygon orientation", () => {
    for (const row of vectors.relativeBearings) {
      assert.equal(
        relativeBearingDegrees(row.targetBearingDeg, row.deviceHeadingDeg),
        row.expected,
      );
    }
    const north = computeArrowPolygon(80, 80, 50, 0);
    assert.equal(north.length, 4);
    assert.deepEqual(north[0], { x: 80, y: 30 });
    const east = computeArrowPolygon(80, 80, 50, 90);
    assert.deepEqual(east[0], { x: 130, y: 80 });
    const south = computeArrowPolygon(80, 80, 50, 180);
    assert.deepEqual(south[0], { x: 80, y: 130 });
    const west = computeArrowPolygon(80, 80, 50, -90);
    assert.deepEqual(west[0], { x: 30, y: 80 });
  });

  it("selects GPS course >= 1.39 m/s (~5 km/h) and magnetic heading below that", () => {
    for (const row of vectors.hybridHeading) {
      const result = selectHybridHeading(row);
      assert.equal(result.headingDeg, row.expected);
      assert.equal(result.source, row.source);
    }
  });

  it("evaluates Position staleness with 60s threshold", () => {
    const baseMs = Date.parse("2026-12-23T10:00:00Z");
    const iso = new Date(baseMs).toISOString();
    for (const row of vectors.staleness) {
      const info = evaluateStaleness(iso, baseMs + row.ageSeconds * 1000);
      assert.equal(info.isStale, row.isStale);
      assert.equal(info.label, row.label);
    }
  });

  it("enforces adaptive 10-15s active / 30-60s dimmed cadence and >=3m / 30s heartbeat gate", () => {
    const cadence = createWatchCadence();
    assert.equal(cadence.getIntervalMs(false), 12000);
    assert.equal(cadence.getIntervalMs(true), 45000);

    const origin = { lat: 37.7749, lng: -122.4194 };
    assert.equal(cadence.shouldAttachPosition(origin, 1000), true);
    // < 3m move inside 30s heartbeat window is suppressed.
    assert.equal(cadence.shouldAttachPosition({ lat: 37.774905, lng: -122.4194 }, 13000), false);
    // >= 3m move attaches immediately.
    assert.equal(cadence.shouldAttachPosition({ lat: 37.775, lng: -122.4194 }, 15000), true);
    // Small move after 30s heartbeat attaches.
    assert.equal(cadence.shouldAttachPosition({ lat: 37.775005, lng: -122.4194 }, 46000), true);
  });
});

describe("Slice 2: excursion engine onboarding, sync reducer, reciprocity, focus-lock, and errors", () => {
  it("routes blank join_code to CREATE (Host) and valid code to JOIN", () => {
    assert.deepEqual(
      resolveOnboardingAction({ displayName: " Alex ", joinCode: "" }),
      { ok: true, mode: "CREATE", displayName: "Alex", joinCode: null },
    );
    assert.deepEqual(
      resolveOnboardingAction({ displayName: "Maya", joinCode: "k7m-olx" }),
      { ok: true, mode: "JOIN", displayName: "Maya", joinCode: "K7M01X" },
    );
    const badCode = resolveOnboardingAction({ displayName: "Maya", joinCode: "ab-12" });
    assert.equal(badCode.ok, false);
    const badName = resolveOnboardingAction({ displayName: "   ", joinCode: "" });
    assert.equal(badName.ok, false);
  });

  it("handles unchanged short-circuit, auto-focus nearest Target, sticky selection, reciprocity, and 404", () => {
    const nowMs = Date.parse("2026-12-23T10:00:00Z");
    const engine = createExcursionEngine({ nowEpochMsProvider: () => nowMs });

    engine.setActiveExcursion({
      excursion_id: "exc-1",
      participant_id: "p-self",
      join_code: "K7M9PX",
      session_token: "secret-tok",
      expires_at: "2026-12-24T10:00:00Z",
    });

    engine.onPosition({
      lat: 37.7749,
      lng: -122.4194,
      alt_m: 100,
      speed_mps: 0,
      recorded_at: "2026-12-23T10:00:00Z",
      elapsed_ms: 1000,
    });
    engine.onMagneticHeading(90);

    const firstReq = engine.buildSyncRequest(1000);
    assert.equal(firstReq.v, 1);
    assert.equal(firstReq.is_paused, false);
    assert.equal(firstReq.since_revision, null);
    assert.equal(firstReq.position.lat, 37.7749);

    engine.applySyncResponse({
      v: 1,
      revision: 3,
      unchanged: false,
      expires_at: "2026-12-24T10:00:00Z",
      excursion_id: "exc-1",
      self_participant_id: "p-self",
      host_participant_id: "p-self",
      join_code: "K7M9PX",
      participants: [
        { participant_id: "p-self", display_name: "Alex", is_host: true, is_paused: false, connected: true },
        { participant_id: "p-far", display_name: "Far", is_host: false, is_paused: false, connected: true },
        { participant_id: "p-near", display_name: "Near", is_host: false, is_paused: false, connected: true },
      ],
      positions: [
        { target_id: "p-far", target_kind: "participant", lat: 37.7849, lng: -122.4194, alt_m: 150, recorded_at: "2026-12-23T10:00:00Z", server_received_at: "2026-12-23T10:00:00Z" },
        { target_id: "p-near", target_kind: "participant", lat: 37.7759, lng: -122.4194, alt_m: 125, recorded_at: "2026-12-23T10:00:00Z", server_received_at: "2026-12-23T09:57:00Z" },
      ],
    });

    let view = engine.getViewState();
    assert.equal(view.isSelfHost, true);
    assert.equal(view.formattedJoinCode, "K7M-9PX");
    assert.equal(view.focusedTarget.targetId, "p-near");
    assert.equal(view.focusedTarget.isStale, true);
    assert.equal(view.focusedTarget.stalenessLabel, "3m ago");
    assert.ok(Math.abs(view.focusedTarget.relativeBearingDeg - -90) < 1.0);
    assert.equal(view.focusedTarget.elevationLabel, "+25 m");

    // Unchanged response preserves roster and Positions.
    engine.applySyncResponse({
      v: 1,
      revision: 3,
      unchanged: true,
      expires_at: "2026-12-24T12:00:00Z",
    });
    assert.equal(engine.getViewState().targets.length, 2);
    assert.equal(engine.buildSyncRequest(15000).since_revision, 3);
    assert.equal(engine.buildSyncRequest(15000).position, undefined);

    // Explicit selection sticks even when another Target is nearer.
    engine.selectTarget("p-far");
    assert.equal(engine.getViewState().focusedTarget.targetId, "p-far");

    // Departure of explicitly selected Target falls back to nearest remaining Target.
    engine.applySyncResponse({
      v: 1,
      revision: 4,
      unchanged: false,
      participants: [
        { participant_id: "p-self", display_name: "Alex", is_host: true, is_paused: false, connected: true },
        { participant_id: "p-near", display_name: "Near", is_host: false, is_paused: false, connected: true },
      ],
      positions: [
        { target_id: "p-near", target_kind: "participant", lat: 37.7759, lng: -122.4194, alt_m: 125, recorded_at: "2026-12-23T10:00:00Z", server_received_at: "2026-12-23T10:00:00Z" },
      ],
    });
    assert.equal(engine.getViewState().focusedTarget.targetId, "p-near");

    // Pause sharing clears visible Targets immediately and suppresses Position upload.
    engine.togglePause();
    view = engine.getViewState();
    assert.equal(view.isPaused, true);
    assert.equal(view.targets.length, 0);
    assert.equal(view.focusedTarget, null);
    engine.onPosition({
      lat: 37.79,
      lng: -122.42,
      speed_mps: 5,
      recorded_at: "2026-12-23T10:01:00Z",
      elapsed_ms: 60000,
    });
    const pausedReq = engine.buildSyncRequest(60000);
    assert.equal(pausedReq.is_paused, true);
    assert.equal(pausedReq.position, undefined);

    // Resume restores visibility on next sync.
    engine.togglePause();
    assert.equal(engine.getViewState().isPaused, false);

    // Transient 500 keeps polling and preserves active state.
    engine.applySyncError({ status: 500, error: "server_busy" });
    view = engine.getViewState();
    assert.equal(view.shouldPoll, true);
    assert.equal(view.errorMessage, "server_busy");

    // 404 terminates polling cleanly with Excursion ended message.
    engine.applySyncError({ status: 404, error: "excursion_not_found" });
    view = engine.getViewState();
    assert.equal(view.active, false);
    assert.equal(view.excursionEnded, true);
    assert.equal(view.shouldPoll, false);
    assert.equal(view.errorMessage, EXCURSION_ENDED_MESSAGE);
  });

  it("handles 401 unauthorized, leave(), and setBackgrounded cadence", () => {
    const engine = createExcursionEngine();
    engine.setActiveExcursion({
      excursion_id: "exc-2",
      participant_id: "p-1",
      session_token: "tok-1",
    });
    assert.equal(engine.getPollIntervalMs(), 12000);
    engine.setBackgrounded(true);
    assert.equal(engine.getPollIntervalMs(), 45000);
    engine.setBackgrounded(false);
    assert.equal(engine.getPollIntervalMs(), 12000);

    engine.applySyncError({ status: 401, error: "unauthorized" });
    let view = engine.getViewState();
    assert.equal(view.active, false);
    assert.equal(view.shouldPoll, false);
    assert.equal(view.excursionEnded, false);
    assert.match(view.errorMessage, /Unauthorized/);

    engine.setActiveExcursion({
      excursion_id: "exc-3",
      participant_id: "p-1",
      session_token: "tok-2",
    });
    engine.leave();
    view = engine.getViewState();
    assert.equal(view.active, false);
    assert.equal(view.shouldPoll, false);
    assert.equal(engine.getCredentials(), null);
  });
});

describe("Slice 3: opt-in local ActivityRecording lifecycle (single pause model)", () => {
  it("defaults to off with Hiking sport and handles leave/end/manual-exit/forced termination", () => {
    const disabled = createActivityRecorderState();
    assert.equal(disabled.enabled, false);
    assert.equal(disabled.sport, "Hiking");
    assert.equal(disabled.onManualExit(), "EXIT_NOW");
    assert.equal(disabled.onLeave(), "NONE");

    const rec = createActivityRecorderState({ recordActivity: true, activitySport: "Cycling" });
    assert.equal(rec.enabled, true);
    assert.equal(rec.sport, "Cycling");
    assert.equal(rec.start(), "STARTED");
    assert.equal(rec.isRecording, true);

    // Before data points exist, exit does not prompt.
    assert.equal(rec.onManualExit(), "EXIT_NOW");

    rec.recordPoint();
    assert.equal(rec.hasData, true);
    assert.equal(rec.onManualExit(), "PROMPT_SAVE_RESUME_DISCARD");
    assert.equal(rec.onExitChoice("resume"), "RESUME");
    assert.equal(rec.onExitChoice("discard"), "DISCARD");
    assert.equal(rec.isRecording, false);

    // Restart with data: leave, 404 excursion end, and forced termination auto-save.
    rec.start();
    rec.recordPoint();
    assert.equal(rec.onLeave(), "AUTO_SAVE");
    assert.equal(rec.isRecording, false);

    rec.start();
    rec.recordPoint();
    assert.equal(rec.onExcursionEnded(), "AUTO_SAVE");

    rec.start();
    rec.recordPoint();
    assert.equal(rec.onForcedTermination(), "AUTO_SAVE");
  });
});

describe("Ticket 04: Zepp OS teleport rejection and accuracy-weighted Kalman position filter", () => {
  it("passes first fix verbatim, rejects multipath teleports, resets after 3, damps jitter, tracks motion, and wraps antimeridian", () => {
    const filter = createPositionFilter();
    const first = { lat: 37.7749, lng: -122.4194, alt_m: 42.5, accuracy_m: 5, speed_mps: 0, elapsed_ms: 1000 };
    assert.deepEqual(filter.filter(first), first);

    // Multipath spike (~500m in 2s) is rejected without corrupting filter state.
    const spike = { lat: 37.7794, lng: -122.4194, alt_m: 42.5, accuracy_m: 10, speed_mps: 0, elapsed_ms: 3000 };
    assert.equal(filter.filter(spike), null);

    // Noisy 40m stationary fix ~15m North is damped to < 2m from origin.
    const jitter = { lat: 37.775035, lng: -122.4194, alt_m: 42.5, accuracy_m: 40, speed_mps: 0, elapsed_ms: 4000 };
    const damped = filter.filter(jitter);
    assert.ok(damped !== null);
    assert.ok(distanceMeters(first, damped) < 2.0, `Expected < 2m jitter, got ${distanceMeters(first, damped)}`);

    // Escape hatch: 3 consecutive rejected teleports reset and accept the new Position.
    const relocated = { lat: 37.7850, lng: -122.4194, alt_m: 15, accuracy_m: 5, speed_mps: 0, elapsed_ms: 6000 };
    assert.equal(filter.filter(relocated), null);
    assert.equal(filter.filter({ ...relocated, elapsed_ms: 7000 }), null);
    const escaped = filter.filter({ ...relocated, elapsed_ms: 8000 });
    assert.ok(escaped !== null);
    assert.equal(escaped.lat, relocated.lat);
    assert.equal(escaped.lng, relocated.lng);

    // Moving participant (~6 m/s northward) tracks within 10m lag.
    filter.reset();
    const stepLatPerSec = 6.0 / 111195.0;
    let latest = filter.filter({ lat: 37.7749, lng: -122.4194, accuracy_m: 5, speed_mps: 6, elapsed_ms: 0 });
    for (let sec = 2; sec <= 20; sec += 2) {
      latest = filter.filter({
        lat: 37.7749 + stepLatPerSec * sec,
        lng: -122.4194,
        accuracy_m: 5,
        speed_mps: 6,
        elapsed_ms: sec * 1000,
      });
    }
    const trueEnd = { lat: 37.7749 + stepLatPerSec * 20, lng: -122.4194 };
    assert.ok(distanceMeters(trueEnd, latest) < 10.0, `Expected < 10m lag, got ${distanceMeters(trueEnd, latest)}`);

    // Antimeridian wraps shortest-arc.
    filter.reset();
    filter.filter({ lat: 0, lng: 179.9999, accuracy_m: 5, speed_mps: 5, elapsed_ms: 1000 });
    const wrapped = filter.filter({ lat: 0, lng: -179.9999, accuracy_m: 5, speed_mps: 5, elapsed_ms: 6000 });
    assert.ok(Math.abs(wrapped.lng) > 179.9, `Expected lng near +/-180, got ${wrapped.lng}`);

    // Out-of-order timestamp is rejected without rewinding; reset() clears pending rejections.
    assert.equal(filter.filter({ lat: 0, lng: -179.999, accuracy_m: 5, speed_mps: 5, elapsed_ms: 5000 }), null);
    assert.equal(filter.filter({ lat: 10, lng: 10, accuracy_m: 5, speed_mps: 0, elapsed_ms: 7000 }), null);
    filter.reset();
    const afterReset = filter.filter({ lat: 40, lng: -74, accuracy_m: 5, speed_mps: 0, elapsed_ms: 100 });
    assert.equal(afterReset.lat, 40);
    assert.equal(afterReset.lng, -74);
  });
});
