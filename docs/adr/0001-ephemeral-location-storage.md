# In-memory ephemeral backend (no database or Valkey in v1)

In v1, the Rust backend holds all active **Excursions** and latest **Positions** strictly in RAM (`RwLock<HashMap>` + `tokio::sync::broadcast` channels + a background TTL reaper), with neither PostgreSQL nor Valkey. A single Rust (`axum` + `tokio`) process comfortably handles 10,000+ concurrent WebSockets on one modest container with lower latency, near-zero hosting cost, and absolute ephemerality (all state vanishes on restart or TTL expiry).

## Considered Options

- **Valkey (Redis fork) for live Positions + pub/sub**: Necessary only when horizontally scaling across multiple backend instances (>50k concurrent connections); premature operational and cost overhead for a single-node v1.
- **PostgreSQL + TimescaleDB for durable state and GPS trails**: Enables persistent friend lists and route history, but adds database operations, backup management, and sensitive-data breach surface unnecessary for an accountless v1.

## Consequences

- Deployment is a single stateless-on-disk OCI container with zero database backups and zero historical location data to leak or purge.
- Product and operational analytics remain unaffected: non-PII metrics (active WebSockets, Excursion counts, durations, coarse IP-derived country counts) are exposed via Prometheus `/metrics`.
- Scaling past a single backend instance (or adding persistent accounts/friends in v2) will introduce Valkey pub/sub and PostgreSQL cleanly behind internal store traits.
