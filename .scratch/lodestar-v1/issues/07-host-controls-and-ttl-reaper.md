# 07: Host controls, Host auto-promotion, and TTL reaper

**What to build:** Complete the **Excursion** lifecycle end-to-end. The **Host** can rotate the join code, extend the 24h timer, or end the **Excursion** early from an Android Host controls sheet. Any **Participant** can leave explicitly; if the **Host** leaves, the backend automatically promotes the earliest remaining **Participant** to **Host** (broadcasting `HostChanged`). A background TTL reaper evicts stale **Positions**, expired offline **Participants**, and expired/empty **Excursions** from RAM.

**Blocked by:** 02: Join an Excursion by code and show live Participant roster

**Status:** ready-for-agent

- [ ] Backend implements **Host**-only `POST /v1/excursions/{id}/rotate-code` (invalidates old code without disconnecting peers), `POST /v1/excursions/{id}/extend`, and `POST /v1/excursions/{id}/end` (broadcasts `ExcursionEnded` and removes Excursion from RAM)
- [ ] Backend implements `POST /v1/excursions/{id}/leave`: removes **Participant**, broadcasts `ParticipantLeft`, auto-promotes earliest remaining **Participant** to **Host** (broadcasting `HostChanged`) if the **Host** left, and evicts the **Excursion** if empty
- [ ] Non-**Host** callers receive `403 Forbidden` on Host-only endpoints
- [ ] Background TTL reaper evicts expired **Positions**, expired disconnect-grace **Participants**, and expired **Excursions** from RAM (tested deterministically with an injectable clock)
- [ ] Android `:app` exposes Host controls (Rotate Code, Extend, End Excursion) only when the local **Participant** is **Host**, updates dynamically on `HostChanged`, and cleanly returns all peers to Start/Join on `ExcursionEnded`
