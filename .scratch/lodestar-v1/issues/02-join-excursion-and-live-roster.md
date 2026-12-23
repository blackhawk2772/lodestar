# 02: Join an Excursion by code and show live Participant roster

**What to build:** A second person enters the 6-character join code and their display name in the Android app to join an active **Excursion**. Both the **Host** and joining **Participant** open an authenticated WebSocket (`Authorization: Bearer <session_token>`), immediately receive a `Snapshot` of everyone in the **Excursion**, and see live `ParticipantJoined` updates in the Android UI. Enforces the 30-**Participant** cap, single active **Excursion** per client, and per-IP failed-join rate limiting.

**Blocked by:** 01: Create an Excursion and display shareable join code

**Status:** done

- [x] `POST /v1/excursions/join` normalizes and validates the Crockford Base32 `join_code`, enforces max 30 **Participants**, rate-limits failed join attempts per IP (e.g., 5/min), and returns `{ excursion_id, participant_id, session_token, expires_at }`
- [x] `GET /v1/excursions/{id}/ws` authenticates via `Authorization: Bearer <session_token>`, rejects invalid/unknown tokens, immediately sends a `Snapshot` frame containing all **Participants** (with `is_host`), and broadcasts `ParticipantJoined` to peers
- [x] Joining a new **Excursion** in the Android app cleanly leaves any previously active **Excursion**
- [x] Android `:app` provides a "Join Excursion" screen (6-char code input + display name) and displays the live **Participant** roster once connected
- [x] Backend HTTP+WS seam tests verify join success, case/hyphen-insensitive Crockford lookup, 30-**Participant** cap rejection, failed-join rate limiting, invalid token rejection, and `Snapshot` + `ParticipantJoined` delivery
