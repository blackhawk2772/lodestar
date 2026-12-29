#!/usr/bin/env bash
set -euo pipefail

# Containerized Android phone / Wear OS & emulator helper (zero host ADB/SDK/Gradle installs).
# Uses a persistent ADB server container (lodestar-adb-server) so `connect`, `devices`,
# `reverse`, `install`, and `launch` preserve ADB transport state across invocations.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
BUILDER_IMAGE="${ANDROID_BUILDER_IMAGE:-localhost/lodestar-android-builder:latest}"
ADB_CONTAINER_NAME="${ADB_CONTAINER_NAME:-lodestar-adb-server}"
ADB_PORT="${ADB_PORT:-5037}"
BACKEND_PORT="${BACKEND_PORT:-8080}"
BACKEND_BASE_URL="${BACKEND_BASE_URL:-https://lodestar-backend.fly.dev}"
GRADLE_MODULE="${GRADLE_MODULE:-:app}"
APK_PATH="${APK_PATH:-/workspace/android/app/build/outputs/apk/debug/app-debug.apk}"
MAIN_ACTIVITY="${MAIN_ACTIVITY:-dev.lodestar.app/.MainActivity}"
SCRIPT_NAME="${SCRIPT_NAME:-scripts/android-device.sh}"

tty_flags=()
if [[ -t 0 && -t 1 ]]; then
    tty_flags=(-it)
fi

ensure_adb_server() {
    if ! podman container exists "${ADB_CONTAINER_NAME}" 2>/dev/null; then
        podman run -d --rm \
            --name "${ADB_CONTAINER_NAME}" \
            --network host \
            --userns=keep-id \
            -v "lodestar-adb-keys:/home/ubuntu/.android" \
            "${BUILDER_IMAGE}" \
            adb -a -P "${ADB_PORT}" nodaemon server >/dev/null
        sleep 0.5
    fi
}

run_in_builder() {
    podman run --rm "${tty_flags[@]}" \
        --network host \
        --userns=keep-id \
        -e "ANDROID_ADB_SERVER_ADDRESS=127.0.0.1" \
        -e "ANDROID_ADB_SERVER_PORT=${ADB_PORT}" \
        -v "${REPO_ROOT}:/workspace:z" \
        -v "lodestar-gradle-cache:/home/ubuntu/.gradle" \
        -v "lodestar-adb-keys:/home/ubuntu/.android" \
        "${BUILDER_IMAGE}" \
        "$@"
}

usage() {
    cat <<EOF
Usage: ${SCRIPT_NAME} <command> [args...]

Commands:
  pair <ip:port> [code]   Pair device over Wireless Debugging (adb pair)
  connect <ip:port>       Connect to paired device or emulator (persists via lodestar-adb-server)
  devices                 List connected ADB devices
  reverse [port]          Forward device localhost:<port> to host (default: 8080)
  build [url]             Build ${GRADLE_MODULE} debug APK with -PbackendBaseUrl=<url> (default: https://lodestar-backend.fly.dev)
  install                 Install ${GRADLE_MODULE} debug APK onto connected device (adb install -r)
  launch                  Launch ${MAIN_ACTIVITY} on connected device
  deploy <ip:port>        Connect, reverse tcp:<port>, build ${GRADLE_MODULE} APK, install, and launch (targets <ip:port>)
  adb-stop                Stop the persistent containerized ADB server
EOF
}

cmd="${1:-help}"
shift || true

case "${cmd}" in
    pair)
        if [[ $# -lt 1 ]]; then
            echo "Error: pair requires <ip:port> [pairing-code]" >&2
            exit 1
        fi
        ensure_adb_server
        run_in_builder adb pair "$@"
        ;;
    connect)
        if [[ $# -lt 1 ]]; then
            echo "Error: connect requires <ip:port>" >&2
            exit 1
        fi
        ensure_adb_server
        run_in_builder adb connect "$1"
        ;;
    devices)
        ensure_adb_server
        run_in_builder adb devices -l
        ;;
    reverse)
        port="${1:-${BACKEND_PORT}}"
        ensure_adb_server
        run_in_builder adb reverse "tcp:${port}" "tcp:${port}"
        ;;
    build)
        url="${1:-${BACKEND_BASE_URL}}"
        run_in_builder gradle "${GRADLE_MODULE}:assembleDebug" "-PbackendBaseUrl=${url}" --no-daemon
        ;;
    install)
        ensure_adb_server
        run_in_builder adb install -r "${APK_PATH}"
        ;;
    launch)
        ensure_adb_server
        run_in_builder adb shell am start -n "${MAIN_ACTIVITY}"
        ;;
    deploy)
        if [[ $# -lt 1 ]]; then
            echo "Error: deploy requires <ip:port>" >&2
            exit 1
        fi
        target="$1"
        ensure_adb_server
        run_in_builder bash -euo pipefail -c '
            connect_out="$(adb connect "$1")"
            echo "${connect_out}"
            if ! grep -Eq "(^| )connected to " <<<"${connect_out}"; then
                echo "Error: adb connect failed for $1" >&2
                exit 1
            fi
            adb -s "$1" reverse "tcp:$2" "tcp:$2"
            gradle "$3:assembleDebug" "-PbackendBaseUrl=$4" --no-daemon
            adb -s "$1" install -r "$5"
            adb -s "$1" shell am start -n "$6"
        ' _ "${target}" "${BACKEND_PORT}" "${GRADLE_MODULE}" "${BACKEND_BASE_URL}" "${APK_PATH}" "${MAIN_ACTIVITY}"
        ;;
    adb-stop)
        podman rm -f "${ADB_CONTAINER_NAME}" >/dev/null 2>&1 || true
        ;;
    help|-h|--help)
        usage
        ;;
    *)
        echo "Unknown command: ${cmd}" >&2
        usage >&2
        exit 1
        ;;
esac
