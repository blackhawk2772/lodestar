# Native Kotlin clients (Android phone first, Wear OS standalone in v1.1)

The v1 client is a pure native Kotlin + Jetpack Compose Android phone app structured with a reusable `:shared` Kotlin module (WebSocket client, `kotlinx.serialization` JSON protocol, adaptive GPS cadence, hybrid heading, and bearing math). The standalone Wear OS smartwatch app (no phone companion app required) is sequenced for v1.1 on top of `:shared` once the core compass and sensor loop is validated on real rides and hikes.

## Considered Options

- **Android phone + Standalone Wear OS simultaneously in v1**: Doubles v1 UI surface area, watch auth/join UX, and multi-device publisher arbitration before proving the core compass experience.
- **Flutter (mobile) + Native Kotlin (Wear OS)**: Shares mobile UI across Android and iOS, but still requires native Kotlin for Wear OS (and Swift for watchOS) plus platform-channel glue for foreground GPS and magnetometer fusion.
- **Tethered companion watch app (Wear Data Layer API)**: Forces smartwatch users to install and configure a companion phone app, violating our standalone watch goal.
- **Shared Rust core via UniFFI**: Adds FFI build/tooling overhead unnecessary for v1 without E2EE.

## Consequences

- Single language (Kotlin) and build system (Gradle) with first-class access to Android location, foreground service, and magnetometer/rotation-vector APIs.
- Sequencing Wear OS as v1.1 halves v1 delivery time while `:shared` ensures the watch app reuses the exact same networking and sensor math.
- Expanding to iOS and watchOS later will use native Swift/SwiftUI against the same typed JSON WebSocket contract.
