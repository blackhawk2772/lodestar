#!/usr/bin/env node
/**
 * End-to-end multi-client verification against a LIVE Lodestar Rust backend.
 * Drives the real `createZeppAppController` + `createSideServiceRelay` stack:
 *  - Zepp OS creates Excursion as Host via blank join_code
 *  - Garmin Connect IQ HTTP sync contract (Join via normalized Crockford Base32)
 *  - Android/Wear HTTP sync contract (Join same Excursion)
 *  - Real `scripts/sim_peer.py` moving peer orbiting the same Excursion
 *  - Cross-client distance/bearing parity, staleness aging (>60s),
 *    strict Reciprocity on Pause/Resume, `unchanged: true` short-circuiting,
 *    Host auto-promotion on `POST /leave` (204) + workout auto-save + exit,
 *    clean `404` exit on `POST /end`, and non-PII `/metrics` check.
 */
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import {
  EXCURSION_ENDED_MESSAGE,
  bearingDegrees,
  distanceMeters,
} from "../zepp/shared/excursion-core.js";
import { createZeppAppController } from "../zepp/shared/app-controller.js";
import { createSideServiceRelay } from "../zepp/app-side/http-relay.js";

const baseUrl = (process.argv[2] || "http://127.0.0.1:8080").replace(/\/+$/, "");

async function main() {
  // 1. Health check
  const healthResp = await fetch(`${baseUrl}/healthz`);
  assert.equal(healthResp.status, 200, "Backend /healthz must return 200");
  const health = await healthResp.json();
  assert.equal(health.status, "ok");
  console.log("[PASS] /healthz -> ok");

  const settingsMap = new Map([
    ["display_name", "ZeppHost"],
    ["join_code", ""],
    ["backend_base_url", baseUrl],
    ["record_activity", "true"],
    ["activity_sport", "Hiking"],
  ]);
  const relay = createSideServiceRelay({
    fetchFn: globalThis.fetch,
    settingsStore: { getItem: (k) => (settingsMap.has(k) ? settingsMap.get(k) : null) },
  });

  let nowMs = Date.now();
  let sensorCallbacks = null;
  let sensorsActive = false;
  let workoutSaved = 0;
  let appExits = 0;
  const fakeTimer = {
    setTimeout: () => 1,
    clearTimeout: () => {},
  };

  // 2. Zepp OS creates Excursion via real createZeppAppController (blank join_code -> Host)
  const controller = createZeppAppController({
    relayPort: { request: (req) => relay.handleRequest(req) },
    sensorPort: {
      start(cbs) {
        sensorsActive = true;
        sensorCallbacks = cbs;
      },
      stop() {
        sensorsActive = false;
      },
    },
    workoutPort: {
      start() {},
      recordPosition() {},
      save() { workoutSaved += 1; },
      discard() {},
    },
    timerPort: fakeTimer,
    lifecyclePort: { exitApp() { appExits += 1; } },
    nowEpochMsProvider: () => nowMs,
  });

  await controller.start();
  const initial = controller.getState();
  assert.equal(initial.view.isSelfHost, true);
  assert.equal(sensorsActive, true);
  const joinCode = initial.view.joinCode;
  assert.match(joinCode, /^[0-9A-HJKMNP-TV-Z]{6}$/);
  console.log(`[PASS] Zepp OS controller created Excursion (join_code=${joinCode})`);

  // 3. Garmin joins using lowercased/hyphenated join_code
  const garminJoinCode = `${joinCode.slice(0, 3).toLowerCase()}-${joinCode.slice(3).toLowerCase()}`;
  const garminJoin = await relay.handleRequest({
    type: "JOIN",
    displayName: "GarminRider",
    joinCode: garminJoinCode,
  });
  assert.equal(garminJoin.ok, true);
  const excursionId = garminJoin.data.excursion_id;
  console.log(`[PASS] Garmin joined via formatted code '${garminJoinCode}'`);

  // 4. Android/Wear joins same Excursion
  const androidJoin = await relay.handleRequest({
    type: "JOIN",
    displayName: "AndroidPhone",
    joinCode,
  });
  assert.equal(androidJoin.ok, true);
  assert.equal(androidJoin.data.excursion_id, excursionId);
  console.log("[PASS] Android/Wear client joined same Excursion");

  // 5. Real Python simulated peer joins and publishes 1 moving orbit Position
  const sim = spawnSync(
    "python3",
    [
      "scripts/sim_peer.py",
      "--base-url", baseUrl,
      "--code", joinCode,
      "--name", "TrailBuddy",
      "--lat", "37.7759",
      "--lng", "-122.4194",
      "--radius-m", "50",
      "--count", "1",
    ],
    { encoding: "utf8" },
  );
  assert.equal(sim.status, 0, `sim_peer.py failed: ${sim.stderr}`);
  console.log("[PASS] Live scripts/sim_peer.py joined and published Position");

  // 6. All three contract clients publish Positions; verify cross-client math parity to TrailBuddy
  const selfPos = { lat: 37.7749, lng: -122.4194, alt_m: 100 };
  const garminPos = { lat: 37.7752, lng: -122.4194, alt_m: 110 };
  const androidPos = { lat: 37.7750, lng: -122.4190, alt_m: 105 };
  const nowIso = new Date(nowMs).toISOString();

  await relay.handleRequest({
    type: "SYNC",
    excursionId,
    sessionToken: garminJoin.data.session_token,
    payload: { v: 1, is_paused: false, position: { ...garminPos, recorded_at: nowIso } },
  });
  await relay.handleRequest({
    type: "SYNC",
    excursionId,
    sessionToken: androidJoin.data.session_token,
    payload: { v: 1, is_paused: false, position: { ...androidPos, recorded_at: nowIso } },
  });

  sensorCallbacks.onPosition(selfPos);
  sensorCallbacks.onHeading(0);
  const sync1 = await controller.syncOnce();
  assert.equal(sync1.ok, true);
  assert.equal(sync1.data.unchanged, false);

  const zeppView = controller.getState().view;
  assert.equal(zeppView.targets.length, 3);
  const buddy = zeppView.targets.find((t) => t.displayName === "TrailBuddy");
  assert.ok(buddy, "TrailBuddy must appear in Zepp Targets");
  const buddyServerPos = sync1.data.positions.find((p) => p.target_id === buddy.targetId);
  const refDist = distanceMeters(selfPos, buddyServerPos);
  const refBearing = bearingDegrees(selfPos, buddyServerPos);
  assert.ok(Math.abs(buddy.distanceMeters - refDist) < 1.0);
  assert.ok(Math.abs(buddy.bearingDeg - refBearing) < 0.5);

  const garminSync = await relay.handleRequest({
    type: "SYNC",
    excursionId,
    sessionToken: garminJoin.data.session_token,
    payload: { v: 1, is_paused: false },
  });
  const androidSync = await relay.handleRequest({
    type: "SYNC",
    excursionId,
    sessionToken: androidJoin.data.session_token,
    payload: { v: 1, is_paused: false },
  });
  const gBuddy = garminSync.data.positions.find((p) => p.target_id === buddy.targetId);
  const aBuddy = androidSync.data.positions.find((p) => p.target_id === buddy.targetId);
  assert.equal(gBuddy.lat, buddyServerPos.lat);
  assert.equal(aBuddy.lat, buddyServerPos.lat);
  assert.equal(gBuddy.lng, buddyServerPos.lng);
  assert.equal(aBuddy.lng, buddyServerPos.lng);
  console.log(`[PASS] Cross-client Position & math parity verified (3 contract clients); TrailBuddy=${buddy.distanceLabel}, bearing=${Math.round(buddy.bearingDeg)}°`);
  console.log("[NOTE] Real Garmin/Zepp GUI simulators require interactive vendor logins on the host.");

  // 7. Unchanged short-circuit verification (within 30s heartbeat window)
  const sync2 = await controller.syncOnce();
  assert.equal(sync2.ok, true);
  assert.equal(sync2.data.unchanged, true);
  console.log("[PASS] unchanged: true short-circuit verified on live server");

  // 8. Staleness aging check (advance clock 180s past server_received_at)
  const receivedMs = Date.parse(buddyServerPos.server_received_at);
  nowMs = receivedMs + 180 * 1000;
  const staleBuddy = controller.getState().view.targets.find((t) => t.targetId === buddy.targetId);
  assert.equal(staleBuddy.isStale, true);
  assert.equal(staleBuddy.stalenessLabel, "3m ago");
  console.log("[PASS] Staleness aging verified (3m ago)");

  // 9. Strict Reciprocity on Pause/Resume (single pause model: workout stays active)
  await controller.togglePauseSharing();
  assert.equal(controller.getState().view.targets.length, 0);
  assert.equal(controller.getState().recorder.isRecording, true);
  console.log("[PASS] Strict Reciprocity verified (0 Targets while paused; recording uninterrupted)");

  await controller.togglePauseSharing();
  assert.ok(controller.getState().view.targets.length >= 1);
  console.log("[PASS] Resume restored live Targets immediately");

  // 10. Host leaves (204) -> sensors stop, workout auto-saves, exitApp called, Garmin promoted
  await controller.leaveExcursion();
  assert.equal(sensorsActive, false);
  assert.equal(workoutSaved, 1);
  assert.equal(appExits, 1);
  console.log("[PASS] Zepp Host left (204), stopped sensors, auto-saved workout, and exited");

  const garminSyncAfterLeave = await relay.handleRequest({
    type: "SYNC",
    excursionId,
    sessionToken: garminJoin.data.session_token,
    payload: { v: 1, is_paused: false },
  });
  assert.equal(garminSyncAfterLeave.ok, true);
  assert.equal(garminSyncAfterLeave.data.host_participant_id, garminJoin.data.participant_id);
  assert.equal(garminSyncAfterLeave.data.join_code, joinCode);
  console.log("[PASS] Garmin auto-promoted to Host and received read-only join_code");

  // 11. New Host ends Excursion -> Android receives clean 404 Excursion ended
  const endResp = await fetch(`${baseUrl}/v1/excursions/${excursionId}/end`, {
    method: "POST",
    headers: { Authorization: `Bearer ${garminJoin.data.session_token}` },
  });
  assert.equal(endResp.status, 204);

  const androidAfterEnd = await relay.handleRequest({
    type: "SYNC",
    excursionId,
    sessionToken: androidJoin.data.session_token,
    payload: { v: 1, is_paused: false },
  });
  assert.equal(androidAfterEnd.ok, false);
  assert.equal(androidAfterEnd.status, 404);
  console.log(`[PASS] 404 ${EXCURSION_ENDED_MESSAGE} termination verified`);

  // 12. /metrics must not be exposed on the public port; check internal metrics port
  const publicMetricsResp = await fetch(`${baseUrl}/metrics`);
  assert.equal(publicMetricsResp.status, 404, "Public /metrics must return 404");
  const metricsBaseUrl = (process.argv[3] || process.env.METRICS_BASE_URL || "http://127.0.0.1:9091").replace(/\/+$/, "");
  const metricsResp = await fetch(`${metricsBaseUrl}/metrics`);
  assert.equal(metricsResp.status, 200);
  const metricsText = await metricsResp.text();
  assert.equal(metricsText.includes("37.7749"), false);
  assert.equal(metricsText.includes("-122.4194"), false);
  console.log("[PASS] /metrics hidden on public port and exposes zero PII/coordinates on internal port");

  console.log("\nALL v1.2 CROSS-PLATFORM E2E CHECKS PASSED.");
}

main().catch((err) => {
  console.error("[FAIL]", err);
  process.exit(1);
});
