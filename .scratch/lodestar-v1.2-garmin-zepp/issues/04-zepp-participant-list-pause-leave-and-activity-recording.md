# 04: Zepp OS Participant list, reciprocal Pause/Leave, and opt-in ActivityRecording

**What to build:** Complete the 2-screen Zepp OS 3.0+ app and add opt-in local workout recording. Build Screen 2 — a scrollable **Participant** list (display name, distance, staleness age, read-only 6-character join code when **Host**, tap to focus Screen 1's compass on that **Target**), plus **Pause Sharing** (enforcing strict **Reciprocity**), **Leave Excursion** (via Side Service `POST /leave`), and `404` *Excursion ended* handling. Add the opt-in, off-by-default strictly local activity recording toggle and sport-type selector (`Hiking` default, `Cycling`, `Running`, `Generic`) in companion settings using a single pause model: auto-save on Leave or **Excursion** end, prompt **Save / Resume / Discard** on manual app exit, and auto-save on forced OS termination if data was recorded.

**Blocked by:** 03: Zepp OS SDK simulator, Side Service HTTP Sync, and focus-locked compass

**Status:** resolved

- [x] Screen 2 lists other **Participants** (name, distance, staleness age) and tapping an entry updates the focused **Target** on Screen 1; read-only 6-character join code is shown when **Host** (zero Host moderation controls)
- [x] **Pause Sharing** stops publishing **Positions** and immediately hides other **Targets** (strict **Reciprocity**); **Resume Sharing** restores **Targets** on the next immediate sync
- [x] **Leave Excursion** relays `POST /leave`, stops GPS and polling cleanly, and exits; `404` stops polling and notifies *Excursion ended*
- [x] Companion settings expose `record_activity` (default `false`) and `activity_sport` (`Hiking` default, `Cycling`, `Running`, `Generic`) with zero extra workout UI (no laps, HR zones, or pace alerts)
- [x] When `record_activity` is enabled, strictly local on-device recording runs with a single pause model, shows a small REC indicator on Screen 1, auto-saves on Leave / `404` **Excursion** end, prompts **Save / Resume / Discard** on manual exit, and auto-saves on forced termination when data exists (zero server persistence)
- [x] Pure-JS `node --test` suite covers **Participant** selection, reciprocal Pause/Resume, `404` termination, and local recording lifecycle transitions in CI, verified end-to-end in the Zepp OS Simulator
