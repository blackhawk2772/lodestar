import { Compass, Geolocation } from "@zos/sensor";
import { exit } from "@zos/router";
import { distanceMeters } from "./excursion-core.js";

/**
 * Production Zepp OS 3.0 adapters satisfying createZeppAppController ports.
 * Zero raw coordinates or GPS trails are persisted to disk or logged (AGENTS.md #1,
 * ADR 0001). Because Zepp OS 3.0 third-party mini-programs do not expose a system
 * workout-history write API, createZosWorkoutPort tracks summary metrics strictly
 * in memory to honor the single-pause / REC / exit-prompt lifecycle cleanly.
 */
export function createZosSensorPort() {
  let geo = null;
  let compass = null;
  let geoCb = null;
  let compassCb = null;

  return {
    start({ onPosition, onHeading }) {
      geo = new Geolocation();
      compass = new Compass();

      geoCb = () => {
        if (geo && geo.getStatus() === "A") {
          const lat = geo.getLatitude();
          const lng = geo.getLongitude();
          if (typeof lat === "number" && typeof lng === "number") {
            const sample = { lat, lng };
            if (typeof geo.getAltitude === "function") {
              const alt = geo.getAltitude();
              if (typeof alt === "number" && Number.isFinite(alt)) {
                sample.alt_m = alt;
              }
            }
            onPosition(sample);
          }
        }
      };

      compassCb = () => {
        if (compass && compass.getStatus() === true) {
          const angle = compass.getDirectionAngle();
          if (typeof angle === "number") {
            onHeading(angle);
          }
        }
      };

      geo.onChange(geoCb);
      geo.start();
      compass.onChange(compassCb);
      compass.start();
    },
    stop() {
      if (geo) {
        if (geoCb) geo.offChange(geoCb);
        geo.stop();
        geo = null;
        geoCb = null;
      }
      if (compass) {
        if (compassCb) compass.offChange(compassCb);
        compass.stop();
        compass = null;
        compassCb = null;
      }
    },
  };
}

export function createZosWorkoutPort() {
  let summary = null;
  let lastPos = null;

  return {
    start({ sport }) {
      summary = {
        sport: sport || "Hiking",
        startedAt: Date.now(),
        pointCount: 0,
        distanceMeters: 0,
      };
      lastPos = null;
    },
    recordPosition(pos) {
      if (!summary || !pos) return;
      if (lastPos) {
        summary.distanceMeters += distanceMeters(lastPos, pos);
      }
      lastPos = { lat: pos.lat, lng: pos.lng };
      summary.pointCount += 1;
    },
    save() {
      // Zero raw coordinates or GPS trails persisted to disk (AGENTS.md #1).
      const saved = summary ? { ...summary, finishedAt: Date.now() } : null;
      summary = null;
      lastPos = null;
      return saved;
    },
    discard() {
      summary = null;
      lastPos = null;
    },
  };
}

export function createZosLifecyclePort() {
  return {
    exitApp() {
      exit();
    },
  };
}
