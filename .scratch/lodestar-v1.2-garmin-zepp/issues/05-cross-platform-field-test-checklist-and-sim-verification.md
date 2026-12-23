# 05: Cross-platform multi-device simulator verification and outdoor field-test runbook

**What to build:** Verify full interoperability across all four v1.0–v1.2 clients — Android phone, Wear OS, Garmin Connect IQ, and Zepp OS — plus the containerized simulated peer in a single shared **Excursion** against the local Rust backend, and produce a concise outdoor field-test checklist so all four devices can be tested together on a single real bike ride or hike.

**Blocked by:** 02: Garmin Participant list, reciprocal Pause/Leave, and opt-in ActivityRecording; 04: Zepp OS Participant list, reciprocal Pause/Leave, and opt-in ActivityRecording; `lodestar-v1.1-wear-os` 02: Wear OS Participant list, reciprocal Pause/Leave, dead-zone recovery, and ambient mode

**Status:** resolved

- [x] A live multi-client integration pass runs Android phone (or emulator), Wear OS emulator, Garmin Connect IQ Simulator, Zepp OS Simulator, and the simulated peer simultaneously in one **Excursion** against the local backend
- [x] Verified across all four clients: consistent bearing/distance/elevation math to the same **Target**, strict **Reciprocity** on Pause/Resume, staleness aging when a client stops syncing, **Host** auto-promotion when the **Host** leaves, and clean `404` exit when the **Excursion** ends
- [x] Documented outdoor field-test runbook covers pre-ride setup, bike-frame heading stability check, dead-zone recovery check, battery drain sampling, and verifying local Garmin/Zepp activity saves with zero server persistence
