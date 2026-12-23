# 02: Reciprocal pause and host state over sync

**What to build:** Route **Reciprocity** (pausing and resuming location sharing) and **Host** lifecycle state (join code rotation, **Excursion** extension, **Host** auto-promotion, and early termination) end-to-end through `POST /v1/excursions/{id}/sync` and the Android UI, including the Foreground Service notification actions.

**Blocked by:** 01: Sync endpoint and live compass loop

**Status:** done

- [x] Sending `is_paused: true` on `POST /sync` ignores any uploaded **Position**, immediately returns an empty **Target** list, and never short-circuits to `unchanged: true` across a pause or resume transition
- [x] Resuming (`is_paused: false`) triggers an immediate sync from the Android app and restores all non-expired **Targets** on the compass right away
- [x] Sync responses include the current `host_participant_id`, `expires_at`, and `join_code` (only when the caller is the **Host**), updating the Android UI when a **Host** rotates the code, extends the **Excursion**, or gets auto-promoted after the previous **Host** leaves
- [x] Ending an **Excursion** causes syncing **Participants** to receive `404 ExcursionNotFound`, stop polling cleanly, and display the ended-**Excursion** notice
- [x] Backend and Android unit tests verify **Reciprocity**, **Host** promotion/rotation visibility, and Foreground Service Pause/Resume/Leave actions
