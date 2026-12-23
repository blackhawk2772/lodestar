#!/usr/bin/env bash
set -euo pipefail

# Rootless Podman helper for Zepp OS 3.0+ Simulator + Zeus CLI (no Distrobox or host install needed).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
ZEPP_DIR="${REPO_ROOT}/zepp"
ZEPP_SIM_IMAGE="${ZEPP_SIM_IMAGE:-localhost/lodestar-zepp-sim:local}"
ZEPP_HOME_VOLUME="${ZEPP_HOME_VOLUME:-lodestar-zepp-home}"
CONTAINERFILE="${REPO_ROOT}/deploy/Containerfile.zepp-sim"

tty_flags=()
if [[ -t 0 && -t 1 ]]; then
    tty_flags=(-it)
fi

usage() {
    cat <<'EOF'
Usage: scripts/zepp-sim.sh <command> [args...]

Commands:
  test                   Run pure-JS Zepp OS unit tests on host (node --test)
  setup                  Show pure-Podman Zepp OS Simulator & Zeus CLI setup steps
  build-image [deb_path] Build localhost/lodestar-zepp-sim:local from official .deb (default: simulator_*_linux_amd64.deb in repo root)
  login                  Run interactive `zeus login` inside Podman (persists in lodestar-zepp-home volume)
  build                  Run `zeus build` inside Podman
  dev                    Run `zeus dev` inside Podman (connects to Simulator & local backend)
  sim                    Launch Zepp OS Simulator GUI inside Podman (Wayland / X11)
  shell                  Open an interactive shell inside the simulator container
  help                   Show this help message

Environment overrides:
  ZEPP_SIM_IMAGE         Podman image tag (default: localhost/lodestar-zepp-sim:local)
  ZEPP_HOME_VOLUME       Persistent volume for Zeus login/config (default: lodestar-zepp-home)
EOF
}

require_podman() {
    if ! command -v podman >/dev/null 2>&1; then
        echo "Error: podman not found on PATH." >&2
        exit 1
    fi
}

run_in_container() {
    require_podman
    podman run --rm "${tty_flags[@]}" \
        --network host \
        --userns=keep-id \
        -e "HOME=/home/node" \
        -v "${ZEPP_HOME_VOLUME}:/home/node" \
        -v "${REPO_ROOT}:/workspace:z" \
        "${ZEPP_SIM_IMAGE}" \
        "$@"
}

cmd="${1:-help}"
shift || true

case "${cmd}" in
    test)
        node --test "${ZEPP_DIR}"/test/*.test.js
        ;;
    setup)
        cat <<'EOF'
Zepp OS 3.0+ Simulator setup (pure rootless Podman — no Distrobox needed):

1. Download the official Zepp OS Simulator Linux .deb into the repo root:
   https://docs.zepp.com/docs/guides/tools/simulator/
   (e.g. ./simulator_2.1.3_linux_amd64.deb — ignored by git via *.deb)

2. Build the containerized Simulator + pinned Zeus CLI (@zeppos/zeus-cli@1.10.3):
   ./scripts/zepp-sim.sh build-image

3. Sign in interactively with your Zepp developer account (stored in lodestar-zepp-home volume):
   ./scripts/zepp-sim.sh login

4. Verify pure-JS unit tests:
   ./scripts/zepp-sim.sh test

5. Start the local Lodestar backend:
   ./scripts/dev-backend.sh

6. Launch the Zepp OS Simulator GUI (in one terminal) and `zeus dev` (in another):
   ./scripts/zepp-sim.sh sim
   ./scripts/zepp-sim.sh dev
EOF
        ;;
    build-image)
        require_podman
        deb_path="${1:-}"
        if [[ -z "${deb_path}" ]]; then
            for candidate in "${REPO_ROOT}"/simulator_*_linux_amd64.deb; do
                if [[ -f "${candidate}" ]]; then
                    deb_path="${candidate}"
                    break
                fi
            done
        fi
        if [[ -z "${deb_path}" || ! -f "${deb_path}" ]]; then
            echo "Error: Zepp Simulator .deb not found. Pass path or place simulator_*_linux_amd64.deb in repo root." >&2
            exit 1
        fi
        deb_abs="$(cd "$(dirname "${deb_path}")" && pwd)/$(basename "${deb_path}")"
        deb_name="$(basename "${deb_abs}")"
        if [[ "$(dirname "${deb_abs}")" == "${REPO_ROOT}" ]]; then
            podman build \
                -f "${CONTAINERFILE}" \
                --build-arg "SIMULATOR_DEB=${deb_name}" \
                -t "${ZEPP_SIM_IMAGE}" \
                "${REPO_ROOT}"
        else
            tmp_ctx="$(mktemp -d)"
            trap 'rm -rf "${tmp_ctx}"' EXIT
            cp "${CONTAINERFILE}" "${tmp_ctx}/Containerfile.zepp-sim"
            cp "${deb_abs}" "${tmp_ctx}/${deb_name}"
            podman build \
                -f "${tmp_ctx}/Containerfile.zepp-sim" \
                --build-arg "SIMULATOR_DEB=${deb_name}" \
                -t "${ZEPP_SIM_IMAGE}" \
                "${tmp_ctx}"
        fi
        ;;
    login)
        run_in_container zeus login
        ;;
    build)
        run_in_container bash -euo pipefail -c '
            if [[ ! -d node_modules ]]; then
                npm ci
            fi
            zeus build
        '
        ;;
    dev)
        run_in_container bash -euo pipefail -c '
            if [[ ! -d node_modules ]]; then
                npm ci
            fi
            zeus dev
        '
        ;;
    sim)
        require_podman
        gui_args=(
            --rm "${tty_flags[@]}"
            --network host
            --userns=keep-id
            --security-opt label=disable
            -e "HOME=/home/node"
            -v "${ZEPP_HOME_VOLUME}:/home/node"
            -v "${REPO_ROOT}:/workspace:z"
        )
        if [[ -d /dev/dri ]]; then
            gui_args+=(--device /dev/dri)
        fi
        if [[ -n "${WAYLAND_DISPLAY:-}" && -n "${XDG_RUNTIME_DIR:-}" && -S "${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}" ]]; then
            gui_args+=(
                -e "XDG_RUNTIME_DIR=/tmp/runtime-node"
                -e "WAYLAND_DISPLAY=${WAYLAND_DISPLAY}"
                -v "${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}:/tmp/runtime-node/${WAYLAND_DISPLAY}"
            )
        fi
        if [[ -n "${DISPLAY:-}" && -d /tmp/.X11-unix ]]; then
            gui_args+=(
                -e "DISPLAY=${DISPLAY}"
                -v "/tmp/.X11-unix:/tmp/.X11-unix:ro"
            )
        fi
        podman run "${gui_args[@]}" "${ZEPP_SIM_IMAGE}" \
            /opt/simulator/simulator --no-sandbox --ozone-platform-hint=auto
        ;;
    shell)
        run_in_container bash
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
