# 09: Containerized dev and device testing environment (zero host installs)

**What to build:** Provide a reproducible, rootless Podman-based local testing workflow so the developer can build, install, and manually test the full Lodestar stack (Rust backend + Android phone via Wireless Debugging or containerized noVNC emulator + simulated moving peer **Target**) without installing Rust, Gradle, Android Studio, or `adb` on the host OS.

**Blocked by:** 03: Stream live Positions and render multi-target compass ring

**Status:** ready-for-agent

- [ ] `android/app/build.gradle.kts` accepts an optional `-PbackendBaseUrl=...` Gradle property for debug builds (defaulting to `http://10.0.2.2:8080` for emulator and supporting `http://127.0.0.1:8080` for physical phone `adb reverse`) without editing source files
- [ ] A rootless Podman dev workflow (under `deploy/` or `scripts/`) starts the Rust backend in a container with a persistent Cargo registry volume (`lodestar-cargo-cache`) and `--network host`
- [ ] Provide a containerized physical-phone helper using `localhost/lodestar-android-builder:latest` (`adb pair`, `adb connect`, `adb reverse tcp:8080 tcp:8080`, APK install & launch) and a documented containerized KVM + noVNC Android emulator option (`http://localhost:6080`)
- [ ] Include a lightweight containerized simulated peer script that joins an active **Excursion** by 6-character join code and streams a moving **Target** **Position** over WebSocket so the compass ring, bezel pips, and focus-lock arrow can be exercised live with a single device
- [ ] Document the end-to-end commands concisely in `docs/` (or `README.md`) and verify the full flow runs cleanly with zero host SDK/ADB dependencies
