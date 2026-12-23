# Technical Specification: Lodestar v1.2 — Garmin Connect IQ & Zepp OS Standalone Watch Apps

**Status:** ready-for-agent

## Problem Statement

Endurance cyclists, trail runners, and hikers overwhelmingly wear dedicated sports watches — Garmin (Forerunner, Fenix, Venu) and Amazfit/Zepp OS — rather than general-purpose smartwatches. Because Garmin Connect IQ and Zepp OS do not support raw persistent WebSockets and Garmin Data Fields cannot perform live foreground network requests, these athletes have no glanceable wrist compass to locate companions during an **Excursion**. Furthermore, because Garmin Connect IQ runs only one foreground app at a time, running Lodestar as a standalone app prevents using Garmin's built-in workout screen simultaneously unless Lodestar offers optional local activity recording.

## Solution

Deliver two standalone watch applications — **Garmin Connect IQ** (CIQ 4.0+ / System 5+, Monkey C) and **Zepp OS** (3.0+, JS Device App + Side Service) — in top-level `garmin/` and `zepp/` directories, both talking directly to the existing `POST /v1/excursions/{id}/sync` backend with zero server changes. Both watches share the exact same minimal 2-screen compass UX as Wear OS (focus-locked single-**Target** compass + scrollable **Participant** list with Pause Sharing and Leave), configure onboarding via their native vendor companion settings (Join when a join code is entered, Create when blank), and include an opt-in, off-by-default strictly local `ActivityRecording` toggle with a single pause model and a sport-type selector. Both platforms also include documented local SDK and simulator setup scripts so apps can be compiled and tested end-to-end against the local backend and simulated peers.

## User Stories

1. As a **Participant** wearing a modern Garmin watch (Forerunner 265/965, Fenix 7/8, Venu 3) or Zepp OS 3.0+ watch (Amazfit Balance, T-Rex 3), I want to join an **Excursion** using only my watch and its standard vendor companion app (Garmin Connect or Zepp) for BLE HTTPS relay, so that I do not need a separate Lodestar phone app.
2. As a **Participant**, I want to configure my display name, optional 6-character join code, and backend URL in my watch's vendor companion settings, so that I never have to type on watch buttons.
3. As a **Participant** without a friend's join code (for example, two Garmin or Zepp users starting an outing together), I want leaving the join code blank in companion settings to create a new **Excursion** as **Host** and show the generated 6-character join code on my watch's **Participant** list screen, so that friends can join my **Excursion** immediately.
4. As a **Participant** on a trail or bike ride, I want Screen 1 of my Garmin or Zepp watch to display a high-contrast compass arrow locked onto 1 **Target** at a time, along with **Target** name, distance, elevation delta, and staleness age, so that I can check direction at a glance in bright sunlight.
5. As a **Participant** moving on a bike or on foot, I want my watch compass to use GPS course-over-ground when moving above walking speed and magnetometer/compass heading when slow or stationary, so that the arrow remains steady near metal bike frames.
6. As a **Participant** in a multi-person **Excursion**, I want to switch to Screen 2 (via watch buttons or swipe) to scroll through all other **Participants** (display name, distance, staleness age) and select a different focused **Target**, so that I can track whoever is ahead or behind.
7. As a **Participant**, I want a **Pause Sharing** toggle on Screen 2 that stops publishing my **Position** and immediately hides other **Targets** until I resume, so that strict **Reciprocity** holds identically across phones and sports watches.
8. As a **Participant**, I want a **Leave Excursion** action on Screen 2 that notifies the backend, stops GPS and polling, and cleanly ends the session, so that my watch returns to normal battery usage.
9. As a **Participant** conserving watch and BLE battery, I want my Garmin or Zepp watch to sync every 10–15 seconds while active and 30–60 seconds when backgrounded/dimmed, taking advantage of `unchanged: true` short-circuit responses when nobody moved, so that the watch lasts through a full-day ride or hike.
10. As a **Participant** whose phone loses cellular signal in a valley or temporarily drops BLE to the watch, I want the watch to keep showing the focused **Target**'s last-known **Position** with a clearly aging staleness indicator and recover automatically on the next successful sync, so that brief drops are harmless.
11. As a **Participant** whose **Excursion** ends or expires (`404`), I want the watch to stop polling cleanly and show an *Excursion ended* notice, so that I know the outing is over.
12. As a **Participant** who wants my ride or hike logged in Garmin Connect / Zepp / Strava while Lodestar is in the foreground, I want an **opt-in, off-by-default** toggle in companion settings for strictly local `ActivityRecording`, plus a simple sport-type selector (`Hiking` default, `Cycling`, `Running`, `Generic`), so that my workout is recorded with the right sport tag while zero GPS tracks are ever sent to or stored by Lodestar's server.
13. As a **Participant** with local `ActivityRecording` enabled, I want a single pause model (no separate "Pause Activity" vs. "Pause Sharing" split) where pausing stops sharing and preserves **Reciprocity**, leaving or **Excursion** end auto-saves my local activity, manual app exit prompts **Save / Resume / Discard**, and forced OS termination auto-saves any recorded data, so that I never lose a recorded outing or get confused by two pause buttons.
14. As a developer testing Lodestar on Linux, I want scripted local setup and launch helpers for both the Garmin Connect IQ Simulator and the Zepp OS Simulator (with clear interactive vendor sign-in steps where required), so that I can run both watch apps against the local backend and simulated peers before heading outdoors.

## Implementation Decisions

- **Monorepo Layout & Zero Backend Changes:**
  - Add top-level `garmin/` (Monkey C / Connect IQ 4.0+ / System 5+) and `zepp/` (Zepp OS 3.0+ Device App + JS Side Service) directories.
  - Both apps speak the exact existing `POST /v1/excursions`, `POST /v1/excursions/join`, `POST /v1/excursions/{id}/sync`, and `POST /v1/excursions/{id}/leave` HTTP JSON endpoints with zero backend modifications.
  - Treat `204 No Content` (and platform-specific empty-body success codes on Garmin `makeWebRequest`) as clean success on `POST /leave`.
- **Target Hardware Tier:**
  - **Garmin Connect IQ:** Modern color round watches running CIQ 4.0+ / System 5+ (≥ 256 KB app memory): Forerunner 265, Forerunner 965, Fenix 7 / 8, Venu 3.
  - **Zepp OS:** Modern round watches running Zepp OS 3.0+ (480×480 / 454×454 displays, e.g., Amazfit Balance, T-Rex 3) with JS Side Service (`app-side`) for BLE HTTPS relay.
- **Onboarding & Companion Settings:**
  - Expose four companion settings on both platforms: `display_name`, `join_code` (optional — if populated, join; if blank, create a new **Excursion** as **Host**), `record_activity` (boolean, default `false`), and `activity_sport` (`Hiking` default, `Cycling`, `Running`, `Generic`), plus a configurable `backend_base_url` (defaulting to production, overridable for local simulator testing).
  - Never log coordinates, session tokens, or raw IPs in device/simulator logs.
- **Minimal 2-Screen Watch UX:**
  - **Screen 1 — Focus-Locked Compass:** Single **Target** at a time (arrow, **Target** name, distance, elevation delta, staleness age, paused state banner, and small REC indicator when local `ActivityRecording` is active).
  - **Screen 2 — Participant List & Controls:** Scrollable list of other **Participants** (name, distance, staleness age, tap/select to focus), read-only 6-character join code when **Host**, **Pause Sharing** / **Resume Sharing**, and **Leave Excursion**.
  - **No Host moderation controls** (`rotate-code`, `extend`, `end`) and **no extra workout UI** (no laps, HR zones, or pace alerts).
- **Adaptive Polling & Hybrid Heading:**
  - Poll `POST /sync` at **10–15s** while active and **30–60s** when backgrounded/dimmed, sending `since_revision` to leverage `unchanged: true` short-circuiting and only attaching a new **Position** when displaced ≥ 3m or on heartbeat.
  - Use GPS course-over-ground when moving ≥ ~5 km/h and watch compass/magnetometer heading when slow/stationary.
- **Opt-In Local `ActivityRecording` (Single Pause Model):**
  - Off by default; strictly local on-device via Garmin `ActivityRecording` / Zepp OS workout recording APIs (zero server persistence per ADR 0001).
  - Single pause model: toggling **Pause Sharing** pauses location sharing (enforcing **Reciprocity**) with no separate activity pause control.
  - Lifecycle: auto-save local activity on **Leave Excursion** or `404` **Excursion** end; prompt **Save / Resume / Discard** on manual app exit; auto-save on forced OS termination if recorded data exists.
- **SDK Simulators & CI Boundary:**
  - Provide local setup and run scripts for the Garmin Connect IQ SDK / Simulator (documenting interactive Garmin developer sign-in) and Zepp OS `zeus` CLI / Simulator (documenting interactive Zepp developer sign-in).
  - Isolate pure protocol/bearing/distance/staleness/state logic so unit tests run in standard GitHub Actions CI without storing proprietary vendor credentials.

## Testing Decisions

- **Preferred Seams (Highest Seam Possible):**
  - **Garmin Pure-Logic Seam:** Extract bearing/distance/elevation math, Crockford Base32 normalization, hybrid heading selection, sync state transitions (including `unchanged`, reciprocity pause/resume, `404` termination, and `ActivityRecording` save/discard lifecycle state machine) into testable modules verified via Monkey C unit tests (`monkeydo` test runner locally) and/or cross-checked test vectors in CI.
  - **Zepp OS Pure-Logic Seam:** Extract geospatial math, Crockford Base32 validation, sync payload/response reducer, Side Service HTTP relay logic, and `ActivityRecording` lifecycle state machine into pure JS modules tested directly with Node's built-in test runner (`node --test`) in standard CI — zero external npm test frameworks needed.
  - **Cross-Platform Simulator Integration Seam:** Run Android phone (or emulator), Wear OS emulator, Garmin Connect IQ Simulator, Zepp OS Simulator, and the containerized simulated peer together in one live **Excursion** against the local Rust backend to verify interop, reciprocity, staleness, and `404` exit before outdoor field testing.
- **What Makes a Good Test:** Assert observable behavior (computed bearings/distances against known coordinates, focused **Target** switching, empty **Target** list while paused, clean stop on `404`, and local activity save/prompt transitions) rather than UI drawing primitives.

## Out of Scope

- Legacy monochrome/low-memory Garmin devices (CIQ < 4.0 / < 256 KB memory) and Zepp OS < 3.0.
- Garmin Connect IQ Data Field mode (blocked by Garmin's 5-minute background web-request cap).
- Host moderation controls (`rotate-code`, `extend`, `end`) on Garmin or Zepp OS.
- Linked secondary read-only watch sessions sharing a phone's **Participant** identity.
- Server-side storage of recorded activities or GPS trails (strictly forbidden by ADR 0001).
- Advanced workout UI (laps, heart-rate zones, cadence alerts, structured workouts).

## Further Notes

- Aligned with [ADR 0001](../../docs/adr/0001-ephemeral-location-storage.md), [ADR 0003](../../docs/adr/0003-zero-pii-data-minimization.md), and [ADR 0004](../../docs/adr/0004-cross-platform-watch-sync-and-scope.md).
- Completing v1.2 unblocks the combined real-world outdoor field test across Android phone, Wear OS, Garmin Connect IQ, and Zepp OS.
