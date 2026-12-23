# 02: Garmin Participant list, reciprocal Pause/Leave, and opt-in ActivityRecording

**What to build:** Complete the 2-screen Garmin Connect IQ app and add opt-in local workout recording. Build Screen 2 — a scrollable **Participant** list (display name, distance, staleness age, read-only 6-character join code when **Host**, select any **Participant** to focus Screen 1's compass), plus **Pause Sharing** (enforcing strict **Reciprocity**), **Leave Excursion** (handling `204` / empty-body success cleanly), and `404` *Excursion ended* handling. Add the opt-in, off-by-default strictly local `ActivityRecording` toggle and sport-type selector (`Hiking` default, `Cycling`, `Running`, `Generic`) in companion settings using a single pause model: auto-save on Leave or **Excursion** end, prompt **Save / Resume / Discard** on manual app exit, and auto-save on forced OS termination if data was recorded.

**Blocked by:** 01: Garmin Connect IQ SDK simulator, HTTP Sync core, and focus-locked compass

**Status:** resolved

- [x] Screen 2 lists other **Participants** (name, distance, staleness age) and selecting an entry updates the focused **Target** on Screen 1; read-only 6-character join code is shown when **Host** (zero Host moderation controls)
- [x] **Pause Sharing** stops publishing **Positions** and immediately hides other **Targets** (strict **Reciprocity**); **Resume Sharing** restores **Targets** on the next immediate sync
- [x] **Leave Excursion** calls `POST /leave`, stops GPS and polling cleanly, and exits; `404` stops polling and notifies *Excursion ended*
- [x] Companion settings expose `record_activity` (default `false`) and `activity_sport` (`Hiking` default, `Cycling`, `Running`, `Generic`) with no extra workout UI (no laps, HR zones, or pace alerts)
- [x] When `record_activity` is enabled, a strictly local Garmin `ActivityRecording` session runs with a single pause model (no separate Pause Activity button), shows a small REC indicator on Screen 1, auto-saves on Leave / `404` **Excursion** end, prompts **Save / Resume / Discard** on manual exit, and auto-saves on forced termination when data exists (zero GPS track persistence on the server)
- [x] Unit tests verify the **Participant** selection, reciprocal Pause/Resume, `404` termination, and `ActivityRecording` lifecycle state machine, and manual Connect IQ Simulator run verifies the full flow
