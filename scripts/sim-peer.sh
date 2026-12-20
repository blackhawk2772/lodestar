#!/usr/bin/env bash
set -euo pipefail

# Containerized simulated peer runner (zero host Python/pip installs required).
# Runs scripts/sim_peer.py inside SHA-pinned python:3.12-slim with --network host.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
PYTHON_IMAGE="docker.io/library/python:3.12-slim@sha256:4a68d3169325c47e1bafbb86425220f03fbdff6f079a419e8d39407183288217"

tty_flags=()
if [[ -t 0 && -t 1 ]]; then
    tty_flags=(-it)
fi

exec podman run --rm "${tty_flags[@]}" \
    --network host \
    --userns=keep-id \
    -v "${REPO_ROOT}/scripts:/scripts:ro,z" \
    "${PYTHON_IMAGE}" \
    python3 /scripts/sim_peer.py "$@"
