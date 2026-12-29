# Containerized Dev & Device Testing (Zero Host Installs)

Run the full Lodestar stack — Rust backend, Android APK build/install, and a simulated moving **Target** — using only rootless **Podman** on the host (no local Rust, Gradle, Android SDK, `adb`, or Python dependencies required).

## 1. Build the Android Builder Image (Once)

```bash
podman build -f deploy/Containerfile.android-builder -t lodestar-android-builder .
```

## 2. Start the Containerized Rust Backend

Starts the Axum backend on `http://127.0.0.1:8080` inside a SHA-pinned `rust:1-bookworm` container with a persistent Cargo cache volume (`lodestar-cargo-cache`) and `--network host`:

```bash
./scripts/dev-backend.sh
```

Verify it is up:

```bash
curl -s http://127.0.0.1:8080/healthz
curl -s http://127.0.0.1:8080/metrics | head -n 20
```

## 3. Run on a Physical Android Phone (Wireless Debugging + `adb reverse`)

Enable **Developer options → Wireless debugging** on your phone, then pair and deploy from the container:

```bash
# One-time wireless pairing (use IP:PORT and 6-digit code shown on phone)
./scripts/android-device.sh pair <PHONE_IP>:<PAIR_PORT> <PAIR_CODE>

# Connect, build debug APK (defaults to -PbackendBaseUrl=https://lodestar-backend.fly.dev),
# install, and launch Lodestar. Pass BACKEND_BASE_URL=http://127.0.0.1:8080 to target
# the local containerized backend via adb reverse tcp:8080.
./scripts/android-device.sh deploy <PHONE_IP>:<CONNECT_PORT>
```

Individual subcommands (`connect`, `devices`, `reverse`, `build`, `install`, `launch`, `adb-stop`) are also available (ADB transport state is preserved via a persistent `lodestar-adb-server` container):

```bash
./scripts/android-device.sh help
```

## 4. Alternative: Containerized KVM + noVNC Android Emulator

If you don't have a physical phone handy and your Linux host exposes `/dev/kvm`:

```bash
# Start a containerized Android emulator with browser-accessible noVNC UI at http://localhost:6080
podman run --rm -it \
  --device /dev/kvm \
  -p 6080:6080 \
  -p 5555:5555 \
  -e EMULATOR_DEVICE="Samsung Galaxy S10" \
  -e WEB_VNC=true \
  docker.io/budtmo/docker-android:emulator_14.0@sha256:777bdf6b514d9fc143bc21d8c53f87de8418d93d8c89178c8d936460a43d636a
```

Debug APKs default to `BACKEND_BASE_URL=https://lodestar-backend.fly.dev`. To target a local backend running on the host from the emulator, override `-PbackendBaseUrl` with `http://10.0.2.2:8080` (the Android emulator's host loopback alias):

```bash
./scripts/android-device.sh build http://10.0.2.2:8080
./scripts/android-device.sh connect 127.0.0.1:5555
./scripts/android-device.sh install
./scripts/android-device.sh launch
```

## 5. Exercise Live Compass with the Simulated Peer **Target**

1. Create an **Excursion** in the Android app (or via `POST /v1/excursions`) and note the 6-character join code (e.g. `K7M9PX`).
2. Start the containerized simulated peer (runs `scripts/sim_peer.py` in SHA-pinned `python:3.12-slim` with zero pip installs):

```bash
./scripts/sim-peer.sh --code K7M9PX --name "Trail Buddy" --lat 37.7749 --lng -122.4194 --radius-m 250
# Or against the live Fly.io backend:
./scripts/sim-peer.sh --base-url https://lodestar-backend.fly.dev --code K7M9PX --name "Trail Buddy" --lat 37.7749 --lng -122.4194 --radius-m 250
```

The simulated **Participant** joins the **Excursion**, syncs over `POST /v1/excursions/{id}/sync`, and orbits around the given coordinates so you can watch the compass ring, bezel pips, and focus-lock arrow update live on a single device.

## 6. Standalone Wear OS Watch (`:wear`, v1.1)

Reuse the same rootless Podman builder and persistent `lodestar-adb-server` container to build, test, or deploy the standalone Wear OS app:

```bash
# Test, lint, and build :wear debug APK inside Podman
podman run --rm --userns=keep-id \
  -v "$PWD:/workspace:z" \
  -v lodestar-gradle-cache:/home/ubuntu/.gradle \
  localhost/lodestar-android-builder:latest \
  gradle :wear:testDebugUnitTest :wear:lintDebug :wear:assembleDebug --no-daemon

# Pair and deploy to a physical Wear OS watch over Wireless Debugging
./scripts/wear-device.sh pair <WATCH_IP>:<PAIR_PORT> <PAIR_CODE>
./scripts/wear-device.sh deploy <WATCH_IP>:<CONNECT_PORT>

# Print containerized Wear OS emulator instructions
./scripts/wear-device.sh simulator-help
```
