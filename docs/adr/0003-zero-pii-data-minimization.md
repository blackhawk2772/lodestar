# Accountless v1 with opaque session tokens and zero-PII posture

In v1, Lodestar has no user accounts, no passwords, no OAuth providers, and no email collection. When a device creates or joins a short-lived **Excursion** (via a 6-character Crockford Base32 invite code and a chosen display name), the Rust backend issues an opaque 256-bit CSPRNG `session_token` used as a Bearer token for REST moderation calls and WebSocket authentication. This eliminates trailhead signup friction and ensures a server compromise yields zero PII, passwords, emails, real names, credit cards, or location history.

## Considered Options

- **Local Ed25519 device keypairs + signed nonces**: Proves device identity without accounts, but adds keygen/signing dependencies (`ed25519-dalek`, Android Keystore), canonical signing, and nonce round-trips without providing cross-Excursion identity in a stateless v1.
- **Google OIDC + Passkeys + Email Magic Links with hashed identifiers in PostgreSQL**: Enables persistent friend graphs from day one, but adds three auth stacks, SMTP deliverability overhead, database management, and high onboarding friction at the trailhead.

## Consequences

- Zero-friction 10-second onboarding: anyone with the app can join an **Excursion** immediately via invite code/link.
- A full server compromise reveals no durable user database, no credentials, no emails, no raw IPs, and no historical tracks.
- Persistent friend lists, user blocking, and cross-device identity are deferred to v2 (when PostgreSQL and zero-PII OIDC/Passkey auth will be added).
- Coarse country-level analytics are read from Cloudflare's `CF-IPCountry` edge header in memory, with raw IPs immediately discarded and never logged.
