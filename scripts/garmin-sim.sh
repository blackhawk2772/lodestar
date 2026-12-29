#!/usr/bin/env bash
set -euo pipefail

# Rootless Podman helper for Garmin Connect IQ SDK Manager, Simulator & Monkey C.
# Keeps Fedora/host OS clean (no host WebKitGTK/SDK/JDK installs needed).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
GARMIN_SIM_IMAGE="${GARMIN_SIM_IMAGE:-localhost/lodestar-garmin-sim:local}"
GARMIN_HOME_VOLUME="${GARMIN_HOME_VOLUME:-lodestar-garmin-home}"
DEVICE="${GARMIN_DEVICE:-fr965}"
CONTAINERFILE="${REPO_ROOT}/deploy/Containerfile.garmin-sim"

tty_flags=()
if [[ -t 0 && -t 1 ]]; then
    tty_flags=(-it)
fi

usage() {
    cat <<'EOF'
Usage: scripts/garmin-sim.sh <command> [args...]

Commands:
  setup                  Show pure-Podman Garmin Connect IQ setup steps
  build-image [zip_path] Build localhost/lodestar-garmin-sim:local from connectiq-sdk-manager*.zip
  sdkmanager             Launch Garmin Connect IQ SDK Manager GUI inside Podman (login & download SDK/devices)
  keygen                 Generate RSA 4096 DER developer key inside lodestar-garmin-home volume
  build                  Compile garmin/ with monkeyc (-w) inside Podman
  package                Export signed garmin/bin/lodestar.iq package for Connect IQ Store upload
  test                   Run Monkey C unit tests in the Connect IQ Simulator (monkeydo -t) inside Podman
  sim                    Build and launch Lodestar in the Connect IQ Simulator GUI inside Podman
  shell                  Open an interactive shell inside the Garmin container
  help                   Show this help message

Environment overrides:
  GARMIN_DEVICE          Target device id (default: fr965; also fr265, fenix7, fenix847mm, venu3)
  GARMIN_SIM_IMAGE       Podman image tag (default: localhost/lodestar-garmin-sim:local)
  GARMIN_HOME_VOLUME     Persistent volume for Garmin SDKs, login & dev key (default: lodestar-garmin-home)
EOF
}

require_podman() {
    if ! command -v podman >/dev/null 2>&1; then
        echo "Error: podman not found on PATH." >&2
        exit 1
    fi
}

build_gui_args() {
    gui_args=(
        --rm "${tty_flags[@]}"
        --network host
        --userns=keep-id
        --security-opt label=disable
        -e "HOME=/home/ubuntu"
        -e "WEBKIT_DISABLE_COMPOSITING_MODE=1"
        -e "WEBKIT_DISABLE_DMABUF_RENDERER=1"
        -v "${GARMIN_HOME_VOLUME}:/home/ubuntu"
        -v "${REPO_ROOT}:/workspace:z"
    )
    if [[ -d /dev/dri ]]; then
        gui_args+=(--device /dev/dri)
    fi
    if [[ -n "${WAYLAND_DISPLAY:-}" && -n "${XDG_RUNTIME_DIR:-}" && -S "${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}" ]]; then
        gui_args+=(
            -e "XDG_RUNTIME_DIR=/tmp/runtime-ubuntu"
            -e "WAYLAND_DISPLAY=${WAYLAND_DISPLAY}"
            -v "${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}:/tmp/runtime-ubuntu/${WAYLAND_DISPLAY}"
        )
    fi
    if [[ -n "${DISPLAY:-}" && -d /tmp/.X11-unix ]]; then
        gui_args+=(
            -e "DISPLAY=${DISPLAY}"
            -v "/tmp/.X11-unix:/tmp/.X11-unix:ro"
        )
    fi
}

# Embedded bash snippet that locates the installed Connect IQ SDK inside lodestar-garmin-home.
read -r -d '' RESOLVE_SDK_SNIPPET <<'EOF' || true
sdk_dir=""
if [[ -f "${HOME}/.Garmin/ConnectIQ/current-sdk.cfg" ]]; then
    sdk_dir="$(cat "${HOME}/.Garmin/ConnectIQ/current-sdk.cfg")"
fi
if [[ -z "${sdk_dir}" || ! -d "${sdk_dir}/bin" ]]; then
    sdk_dir="$(find "${HOME}/.Garmin/ConnectIQ/Sdks" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort | tail -n 1 || true)"
fi
if [[ -z "${sdk_dir}" || ! -d "${sdk_dir}/bin" ]]; then
    echo "Error: Connect IQ SDK not found in ${HOME}/.Garmin/ConnectIQ. Run ./scripts/garmin-sim.sh sdkmanager first." >&2
    exit 1
fi
export PATH="${sdk_dir}/bin:${PATH}"
dev_key="${HOME}/.Garmin/developer_key"
if [[ ! -f "${dev_key}" ]]; then
    echo "Error: developer key not found at ${dev_key}. Run ./scripts/garmin-sim.sh keygen first." >&2
    exit 1
fi
EOF

cmd="${1:-help}"
shift || true

case "${cmd}" in
    setup)
        cat <<'EOF'
Garmin Connect IQ SDK & Simulator setup (pure rootless Podman — no host installs):

1. Download connectiq-sdk-manager-linux.zip into the repo root:
   https://developer.garmin.com/connect-iq/sdk/
   (ignored by git via connectiq-sdk-manager*.zip)

2. Build the containerized SDK Manager + JDK 17 image:
   ./scripts/garmin-sim.sh build-image

3. Open the SDK Manager GUI, sign in with your Garmin developer account, and
   download Connect IQ SDK 4.0+ / System 5+ plus devices (fr265, fr965, fenix7, fenix847mm, venu3):
   ./scripts/garmin-sim.sh sdkmanager

4. Generate a local developer signing key (stored in lodestar-garmin-home volume):
   ./scripts/garmin-sim.sh keygen

5. Start the local Lodestar backend:
   ./scripts/dev-backend.sh

6. Build, run Monkey C unit tests, or launch the Simulator:
   ./scripts/garmin-sim.sh build
   ./scripts/garmin-sim.sh test
   ./scripts/garmin-sim.sh sim
EOF
        ;;
    build-image)
        require_podman
        zip_path="${1:-}"
        if [[ -z "${zip_path}" ]]; then
            for candidate in "${REPO_ROOT}"/connectiq-sdk-manager*.zip; do
                if [[ -f "${candidate}" ]]; then
                    zip_path="${candidate}"
                    break
                fi
            done
        fi
        if [[ -z "${zip_path}" || ! -f "${zip_path}" ]]; then
            echo "Error: connectiq-sdk-manager-linux.zip not found. Pass path or place it in repo root." >&2
            exit 1
        fi
        zip_abs="$(cd "$(dirname "${zip_path}")" && pwd)/$(basename "${zip_path}")"
        zip_name="$(basename "${zip_abs}")"
        if [[ "$(dirname "${zip_abs}")" == "${REPO_ROOT}" ]]; then
            podman build \
                -f "${CONTAINERFILE}" \
                --build-arg "SDKMANAGER_ZIP=${zip_name}" \
                -t "${GARMIN_SIM_IMAGE}" \
                "${REPO_ROOT}"
        else
            tmp_ctx="$(mktemp -d)"
            trap 'rm -rf "${tmp_ctx}"' EXIT
            cp "${CONTAINERFILE}" "${tmp_ctx}/Containerfile.garmin-sim"
            cp "${zip_abs}" "${tmp_ctx}/${zip_name}"
            podman build \
                -f "${tmp_ctx}/Containerfile.garmin-sim" \
                --build-arg "SDKMANAGER_ZIP=${zip_name}" \
                -t "${GARMIN_SIM_IMAGE}" \
                "${tmp_ctx}"
        fi
        ;;
    sdkmanager)
        require_podman
        build_gui_args
        podman run "${gui_args[@]}" "${GARMIN_SIM_IMAGE}" sdkmanager
        ;;
    keygen)
        require_podman
        podman run --rm "${tty_flags[@]}" \
            --userns=keep-id \
            -e "HOME=/home/ubuntu" \
            -v "${GARMIN_HOME_VOLUME}:/home/ubuntu" \
            "${GARMIN_SIM_IMAGE}" bash -euo pipefail -c '
                mkdir -p "${HOME}/.Garmin"
                if [[ -f "${HOME}/.Garmin/developer_key" ]]; then
                    echo "Developer key already exists at ${HOME}/.Garmin/developer_key"
                    exit 0
                fi
                openssl genrsa -out "${HOME}/.Garmin/developer_key.pem" 4096
                openssl pkcs8 -topk8 -inform PEM -outform DER -in "${HOME}/.Garmin/developer_key.pem" -out "${HOME}/.Garmin/developer_key" -nocrypt
                chmod 600 "${HOME}/.Garmin/developer_key.pem" "${HOME}/.Garmin/developer_key"
                echo "Generated ${HOME}/.Garmin/developer_key"
            '
        ;;
    build)
        require_podman
        podman run --rm "${tty_flags[@]}" \
            --userns=keep-id \
            -e "HOME=/home/ubuntu" \
            -e "GARMIN_DEVICE=${DEVICE}" \
            -v "${GARMIN_HOME_VOLUME}:/home/ubuntu" \
            -v "${REPO_ROOT}:/workspace:z" \
            "${GARMIN_SIM_IMAGE}" bash -euo pipefail -c "
                ${RESOLVE_SDK_SNIPPET}
                mkdir -p /workspace/garmin/bin
                monkeyc -f /workspace/garmin/monkey.jungle -d \"\${GARMIN_DEVICE}\" -o /workspace/garmin/bin/lodestar.prg -y \"\${dev_key}\" -w
            "
        ;;
    package)
        require_podman
        podman run --rm "${tty_flags[@]}" \
            --userns=keep-id \
            -e "HOME=/home/ubuntu" \
            -v "${GARMIN_HOME_VOLUME}:/home/ubuntu" \
            -v "${REPO_ROOT}:/workspace:z" \
            "${GARMIN_SIM_IMAGE}" bash -euo pipefail -c "
                ${RESOLVE_SDK_SNIPPET}
                mkdir -p /workspace/garmin/bin
                monkeyc -e -f /workspace/garmin/monkey.jungle -o /workspace/garmin/bin/lodestar.iq -y \"\${dev_key}\" -w
            "
        ;;
    test)
        require_podman
        build_gui_args
        podman run "${gui_args[@]}" \
            -e "GARMIN_DEVICE=${DEVICE}" \
            "${GARMIN_SIM_IMAGE}" bash -euo pipefail -c "
                ${RESOLVE_SDK_SNIPPET}
                mkdir -p /workspace/garmin/bin
                monkeyc -f /workspace/garmin/monkey.jungle -d \"\${GARMIN_DEVICE}\" -o /workspace/garmin/bin/lodestar-test.prg -y \"\${dev_key}\" --unit-test -w
                connectiq &
                sim_pid=\$!
                trap 'kill \"\${sim_pid}\" 2>/dev/null || true' EXIT
                for _ in \$(seq 1 30); do
                    if (echo >/dev/tcp/127.0.0.1/1234) >/dev/null 2>&1; then
                        break
                    fi
                    sleep 0.5
                done
                monkeydo /workspace/garmin/bin/lodestar-test.prg \"\${GARMIN_DEVICE}\" -t
            "
        ;;
    sim)
        require_podman
        build_gui_args
        podman run "${gui_args[@]}" \
            -e "GARMIN_DEVICE=${DEVICE}" \
            "${GARMIN_SIM_IMAGE}" bash -euo pipefail -c "
                ${RESOLVE_SDK_SNIPPET}
                mkdir -p /workspace/garmin/bin
                monkeyc -f /workspace/garmin/monkey.jungle -d \"\${GARMIN_DEVICE}\" -o /workspace/garmin/bin/lodestar.prg -y \"\${dev_key}\" -w
                connectiq &
                sim_pid=\$!
                trap 'kill \"\${sim_pid}\" 2>/dev/null || true' EXIT
                for _ in \$(seq 1 30); do
                    if (echo >/dev/tcp/127.0.0.1/1234) >/dev/null 2>&1; then
                        break
                    fi
                    sleep 0.5
                done
                monkeydo /workspace/garmin/bin/lodestar.prg \"\${GARMIN_DEVICE}\"
                wait \"\${sim_pid}\"
            "
        ;;
    shell)
        require_podman
        build_gui_args
        podman run "${gui_args[@]}" "${GARMIN_SIM_IMAGE}" bash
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
