# Lodestar Cross-Platform Outdoor Field-Test Runbook (v1.0–v1.2)

Verify **Android phone (`:app`)**, **Wear OS (`:wear`)**, **Garmin Connect IQ (`garmin/`)**, and **Zepp OS (`zepp/`)** together in a single live **Excursion** outdoors.

## 1. Pre-Ride Setup

- Start or point all clients at the same backend URL (`https://...` or local tunnel).
- **Android phone**: install latest debug/release APK; grant fine location + notifications.
- **Wear OS**: install `:wear` APK via `./scripts/wear-device.sh deploy <WATCH_IP>:<PORT>`.
- **Garmin Connect IQ**: configure companion settings (`display_name`, `join_code` blank to create as **Host** or populated to join, `backend_base_url`, optional `record_activity` + `activity_sport`).
- **Zepp OS**: configure companion settings identically in the Zepp app.
- Record starting battery percentage on each device.

## 2. Trailhead Onboarding & Consistency Check

1. Create an **Excursion** on one device (confirm 6-character Crockford Base32 join code `XXX-XXX`).
2. Join from the remaining three devices (test lowercase/hyphenated code input).
3. Stand ~100 m apart in two pairs and verify all four screens show matching:
   - **Target** name and bearing direction
   - Distance (within GPS accuracy)
   - Elevation delta (when altitude is available)

## 3. Bike-Frame Heading Stability Check

1. Mount phone and/or watch near metal handlebars.
2. While stationary: confirm magnetometer heading is stable (calibrate figure-8 on Android/Wear if prompted).
3. Ride at ≥ 10 km/h: confirm heading transitions smoothly to GPS course-over-ground without wobble.

## 4. Reciprocity & Host Continuity Check

1. Toggle **Pause Sharing** on each platform in turn:
   - Confirm the paused device immediately hides all other **Targets**.
   - Confirm peer devices stop receiving fresh **Position** updates from the paused device.
2. Toggle **Resume Sharing**: confirm **Targets** return on the next sync tick.
3. Have the **Host** tap **Leave Excursion**: confirm an active peer is auto-promoted to **Host** and sees the read-only join code.

## 5. Dead-Zone Recovery & Staleness Check

1. Enable Airplane Mode on one client for 3 minutes.
2. Confirm peers keep showing its last-known **Position** with aging staleness (`2m ago`, `3m ago`).
3. Disable Airplane Mode and confirm automatic reconnect without re-entering the join code.

## 6. Local `ActivityRecording` & Zero Server Persistence Check (Garmin & Zepp)

1. Enable `record_activity = true` with `activity_sport = Cycling` (or `Hiking`).
2. Confirm small `REC` indicator appears on Screen 1 with zero extra workout UI.
3. Confirm toggling **Pause Sharing** does not expose a second "Pause Activity" button.
4. Test manual exit prompt (**Save / Resume / Discard**), then **Leave Excursion** (auto-save).
5. On **Garmin**, confirm the native local FIT activity appears in Garmin Connect; on **Zepp OS 3.0**, verify the single-pause/`REC`/exit-prompt lifecycle works strictly in memory (third-party Zepp OS 3.0 mini-programs cannot write to system workout history, and Lodestar persists zero raw GPS trails to disk). On both platforms, confirm Lodestar backend `/metrics` and logs contain zero coordinates or GPS trails.

## 7. Post-Ride Teardown

- End the **Excursion** and confirm all remaining clients stop polling cleanly and show *Excursion ended*.
- Record ending battery percentages and duration for each device.
