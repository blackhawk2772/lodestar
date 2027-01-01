import assert from "node:assert/strict";
import { describe, it } from "node:test";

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
} from "../core.js";

describe("web core join codes and share links", () => {
  it("normalizes and formats Crockford Base32 join codes", () => {
    assert.equal(normalizeJoinCode("k7m-9px"), "K7M9PX");
    assert.equal(normalizeJoinCode("ilo 000"), "110000");
    assert.equal(normalizeJoinCode("12345"), null);
    assert.equal(normalizeJoinCode("ABCDEU"), null);
    assert.equal(formatJoinCode("k7m9px"), "K7M-9PX");
    assert.equal(formatJoinCode("bad"), "");
  });

  it("extracts join codes safely from /join/{code} paths", () => {
    assert.equal(extractJoinCodeFromPath("/join/K7M9PX"), "K7M-9PX");
    assert.equal(extractJoinCodeFromPath("/join/k7m-9px/"), "K7M-9PX");
    assert.equal(extractJoinCodeFromPath("/join/invalid"), null);
    assert.equal(extractJoinCodeFromPath("/join/<script>alert(1)</script>"), null);
    assert.equal(extractJoinCodeFromPath("/other/K7M9PX"), null);
    assert.equal(extractJoinCodeFromPath("/join/%E0%A4%A"), null);
  });

  it("builds canonical share URLs", () => {
    assert.equal(
      buildJoinShareUrl("https://lodestar-backend.fly.dev/", "k7m-9px"),
      "https://lodestar-backend.fly.dev/join/K7M9PX",
    );
    assert.equal(buildJoinShareUrl("https://lodestar-backend.fly.dev", "bad"), "");
  });

  it("validates display names by Unicode code points", () => {
    assert.equal(normalizeDisplayName("  Alex  "), "Alex");
    assert.equal(normalizeDisplayName("   "), null);
    assert.equal(normalizeDisplayName("a".repeat(32)), "a".repeat(32));
    assert.equal(normalizeDisplayName("a".repeat(33)), null);
  });
});

describe("web core geospatial math and formatting", () => {
  it("computes bearing, distance, elevation delta, and relative bearing", () => {
    const origin = { lat: 40.0, lng: -3.0, alt_m: 650 };
    const north = { lat: 40.01, lng: -3.0, alt_m: 692 };
    const b = bearingDegrees(origin, north);
    assert.ok(b < 0.01 || b > 359.99);
    const d = distanceMeters(origin, north);
    assert.ok(d > 1100 && d < 1120);
    assert.equal(elevationDeltaMeters(origin, north), 42);
    assert.equal(elevationDeltaMeters(origin, { lat: 40, lng: -3 }), null);
    assert.equal(relativeBearingDegrees(10, 350), 20);
    assert.equal(relativeBearingDegrees(350, 10), -20);
  });

  it("uses Nearby and stepped distance rounding", () => {
    assert.equal(formatDistance(0), "Nearby");
    assert.equal(formatDistance(9.9), "Nearby");
    assert.equal(formatDistance(12), "10 m");
    assert.equal(formatDistance(13), "15 m");
    assert.equal(formatDistance(244), "240 m");
    assert.equal(formatDistance(996), "1.0 km");
    assert.equal(formatDistance(1460), "1.5 km");
    assert.equal(formatElevationDelta(42.4), "+42 m");
    assert.equal(formatElevationDelta(-8.2), "-8 m");
    assert.equal(formatElevationDelta(0), "0 m");
  });

  it("selects hybrid heading and evaluates staleness", () => {
    assert.deepEqual(
      selectHybridHeading({ magneticHeadingDeg: 90, gpsCourseDeg: 180, speedMps: 2.0 }),
      { headingDeg: 180, source: "gps_course" },
    );
    assert.deepEqual(
      selectHybridHeading({ magneticHeadingDeg: 90, gpsCourseDeg: 180, speedMps: 0.8 }),
      { headingDeg: 90, source: "magnetometer" },
    );
    assert.deepEqual(
      selectHybridHeading({ magneticHeadingDeg: null, gpsCourseDeg: null, speedMps: 0 }),
      { headingDeg: 0, source: "none" },
    );

    const now = Date.parse("2027-01-01T12:05:00Z");
    assert.equal(evaluateStaleness("2027-01-01T12:04:30Z", now).isStale, false);
    assert.equal(evaluateStaleness("2027-01-01T12:03:00Z", now).label, "2m ago");
    assert.equal(evaluateStaleness("2027-01-01T10:00:00Z", now).label, "2h ago");
  });
});

describe("web core PositionFilter and target selection", () => {
  it("drops low-accuracy fixes, rejects teleports, resets after 3, and damps jitter", () => {
    const filter = new PositionFilter();
    assert.equal(filter.update({ lat: 40, lng: -3, accuracy_m: 120, timestampMs: 1000 }), null);

    const first = filter.update({ lat: 40.0, lng: -3.0, accuracy_m: 10, timestampMs: 1000 });
    assert.equal(first.lat, 40.0);

    // Multipath teleport (>150 m/s over 1s)
    assert.equal(filter.update({ lat: 40.01, lng: -3.0, accuracy_m: 10, timestampMs: 2000 }), null);
    assert.equal(filter.update({ lat: 40.02, lng: -3.0, accuracy_m: 10, timestampMs: 3000 }), null);
    // 3rd consecutive jumps resets the filter
    const resetFix = filter.update({ lat: 40.03, lng: -3.0, accuracy_m: 10, timestampMs: 4000 });
    assert.ok(resetFix !== null);
    assert.equal(resetFix.lat, 40.03);

    // Small jitter should be smoothed between previous and new value
    const smoothed = filter.update({ lat: 40.0301, lng: -3.0, accuracy_m: 20, timestampMs: 5000 });
    assert.ok(smoothed.lat > 40.03 && smoothed.lat < 40.0301);
  });

  it("keeps sticky focus or picks nearest peer with a Position", () => {
    const participants = [
      { participant_id: "self", display_name: "Me" },
      { participant_id: "far", display_name: "Far" },
      { participant_id: "near", display_name: "Near" },
    ];
    const positions = new Map([
      ["far", { lat: 40.05, lng: -3.0 }],
      ["near", { lat: 40.002, lng: -3.0 }],
    ]);
    const selfPos = { lat: 40.0, lng: -3.0 };

    assert.equal(selectDisplayTarget(participants, positions, "self", null, selfPos).participant_id, "near");
    assert.equal(selectDisplayTarget(participants, positions, "self", "far", selfPos).participant_id, "far");
    assert.equal(selectDisplayTarget(participants, positions, "self", "gone", selfPos).participant_id, "near");
  });
});
