# 03: Simulated peer and observability over sync

**What to build:** Migrate the containerized simulated peer from WebSockets to `POST /v1/excursions/{id}/sync` so local and physical-phone outdoor tests run on the real sync transport, and update Prometheus `/metrics` and non-PII structured logs to report active synced **Participants** and `/sync` request metrics.

**Blocked by:** 01: Sync endpoint and live compass loop

**Status:** done

- [x] The simulated peer joins an **Excursion**, publishes moving **Positions** via `POST /sync`, respects `unchanged` responses, and exits cleanly when the **Excursion** ends (`404`)
- [x] Simulated peer unit tests (`unittest`) pass against the new sync transport with zero WebSocket dependency
- [x] Prometheus `/metrics` exposes active synced **Participants** and `/sync` request counts/outcomes without logging or exporting coordinates, tokens, or raw IPs
- [x] End-to-end local check with the containerized backend, simulated peer, and Android build works cleanly
