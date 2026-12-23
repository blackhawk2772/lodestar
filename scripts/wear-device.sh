#!/usr/bin/env bash
set -euo pipefail

# Thin Wear OS adapter over scripts/android-device.sh (zero duplicated ADB/Podman logic).
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

case "${1:-help}" in
    simulator-help)
        cat <<'EOF'
Containerized Wear OS testing options (zero host Android Studio / SDK installs):

1. Build & verify :wear (unit tests, lint, debug APK) in Podman:
   podman run --rm --userns=keep-id \
     -v "$PWD:/workspace:z" \
     -v lodestar-gradle-cache:/home/ubuntu/.gradle \
     localhost/lodestar-android-builder:latest \
     gradle :shared:test :android-core:lintDebug :wear:testDebugUnitTest :wear:lintDebug :wear:assembleDebug --no-daemon

2. Physical Wear OS watch over Wireless Debugging (recommended for GPS + magnetometer):
   ./scripts/wear-device.sh pair <WATCH_IP>:<PAIR_PORT> <PAIR_CODE>
   ./scripts/wear-device.sh deploy <WATCH_IP>:<CONNECT_PORT>

3. Containerized KVM + noVNC emulator (requires /dev/kvm):
   ./scripts/wear-device.sh build http://10.0.2.2:8080
   ./scripts/wear-device.sh connect 127.0.0.1:5555
   ./scripts/wear-device.sh install
   ./scripts/wear-device.sh launch
EOF
        exit 0
        ;;
esac

export GRADLE_MODULE=":wear"
export APK_PATH="/workspace/android/wear/build/outputs/apk/debug/wear-debug.apk"
export MAIN_ACTIVITY="dev.lodestar.wear/.MainActivity"
export SCRIPT_NAME="scripts/wear-device.sh"

exec "${SCRIPT_DIR}/android-device.sh" "$@"
